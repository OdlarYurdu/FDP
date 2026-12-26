"""Makes the models of the app from models/*.onnx: already optimized, in the format that needs no parser and no optimizer on the
phone, and with the big tables of weights as 8-bit numbers again (engine/model.h reads them). Usage: pack.py MODELS OUTPUT.
Needs onnxruntime in the version of engine/build.sh."""
import glob, os, struct, sys

os.environ['ORT_DISABLE_TELEMETRY'] = '1'
import numpy as np
import onnxruntime as ort
import onnxruntime.tools.ort_format_model  # makes the next import possible
from ort_flatbuffers_py.fbs.InferenceSession import InferenceSession


def convert(model, to):
    o = ort.SessionOptions()
    # The next level up would arrange the pictures in memory for the processor of this computer.
    o.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED
    o.optimized_model_filepath = to
    o.log_severity_level = 3
    o.add_session_config_entry('session.save_model_format', 'ORT')
    ort.InferenceSession(model, o, providers=['CPUExecutionProvider'])


def floats(data):
    """The tables of float weights in a converted model, with their places in the file."""
    graph = InferenceSession.GetRootAsInferenceSession(data, 0).Model().Graph()
    begin = np.frombuffer(data, np.uint8).ctypes.data
    for t in (graph.Initializers(i) for i in range(graph.InitializersLength())):
        if t.DataType() == 1 and t.RawDataLength():
            raw = t.RawDataAsNumpy()
            yield raw.ctypes.data - begin, raw.view('<f4').reshape([t.Dims(i) for i in range(t.DimsLength())])


def eight_bit(w):
    """How shrink.py kept [w]: whole numbers up to 127 times a scale for every channel, or None."""
    for axis in range(min(w.ndim, 2)):
        rows = np.moveaxis(w, axis, 0).reshape(w.shape[axis], -1)
        most = np.abs(rows).max(1, keepdims=True)
        numbers = np.rint(np.divide(rows * 127., most, where=most > 0, out=np.zeros(rows.shape)))
        # The scale was rounded to a float: of its neighbours the one that gives the weights back best.
        near = [most / np.float32(127)]
        near += [np.nextafter(near[0], np.float32(to)) for to in (0, np.inf)]
        off = np.stack([np.abs(numbers.astype('f4') * s - rows).max(1) for s in near])
        if (off.min(0) <= 1e-6 * most[:, 0]).all():
            scales = np.choose(off.argmin(0), [s[:, 0] for s in near])
            back = np.moveaxis(numbers.reshape(np.moveaxis(w, axis, 0).shape), 0, axis)
            return scales.astype('<f4'), back.astype(np.int8), int(np.prod(w.shape[axis + 1:]))


def pack(data):
    out, done, tables = b'', 0, 0
    for at, w in sorted(floats(data), key=lambda t: t[0]):
        if w.size >= 1024 and (small := eight_bit(w)):
            scales, numbers, run = small
            out += struct.pack('<4I', at, w.size, len(scales), run) + data[done:at] + scales.tobytes() + numbers.tobytes()
            done = at + w.nbytes
            tables += 1
    return struct.pack('<4s2I', b'FDPM', len(data), tables) + out + data[done:]


if __name__ == '__main__':
    models, to = sys.argv[1:3]
    os.makedirs(to, exist_ok=True)
    for f in sorted(glob.glob(f'{models}/*.onnx')):
        name = f'{to}/{os.path.basename(f)[:-5]}'
        convert(f, name + '.ort')
        with open(name + '.ort', 'rb') as i, open(name + '.bin', 'wb') as o:
            o.write(pack(i.read()))
        if '--keep' not in sys.argv: os.remove(name + '.ort')
        print(f'{name}.bin', os.path.getsize(name + '.bin'))
