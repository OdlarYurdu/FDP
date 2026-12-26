"""Asks every model of the app and its original the same questions: the first with the small engine (the program try, made by
build.sh), the second with the official ONNX Runtime. Usage: compare.py TRY PACKED ORIGINALS [THREADS [RUNS]]
TRY may have several words, like "qemu-aarch64 build/arm64-v8a/try"; one run is enough there, as times mean nothing."""
import os, shlex, struct, subprocess, sys, tempfile, time

os.environ['ORT_DISABLE_TELEMETRY'] = '1'
import numpy as np
import onnxruntime as ort

program, packed, originals = shlex.split(sys.argv[1]), *sys.argv[2:4]
threads = sys.argv[4] if len(sys.argv) > 4 else '2'
runs = int(sys.argv[5]) if len(sys.argv) > 5 else 5
# What the app sends: Cleaner, PaperFinder, Flattener and TextReader.
shapes = {
    'clean': [(512, 512)], 'print': [(512, 512)], 'corners': [(256, 256)], 'flatten': [(712, 488)],
    'lines': [(960, 672), (320, 960), (32, 32)], 'letters': [(48, 320), (48, 48), (48, 1203)],
}


def page(h, w):
    """Something like a page: dark strokes on lighter paper, a shadow and noise."""
    r = np.random.default_rng(h * w)
    y, x = np.mgrid[0:h, 0:w]
    light = 0.9 - 0.4 * x / w + 0.03 * r.standard_normal((h, w))
    light[(y // 7 % 3 == 0) & (r.random((h, w // 5 + 1)).repeat(5, 1)[:, :w] > 0.4)] *= 0.2
    return np.clip(np.stack([light, light * 0.95, light * 0.85]), 0, 1)[None].astype('<f4')


bad = 0
for name, sizes in shapes.items():
    o = ort.SessionOptions()
    # Without the arrangement of pictures in memory that exists only for the processors of computers.
    o.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED
    o.intra_op_num_threads = int(threads)
    # As in model.h, so that the times can be compared.
    o.enable_cpu_mem_arena = o.enable_mem_pattern = False
    o.log_severity_level = 3
    start = time.perf_counter()
    session = ort.InferenceSession(f'{originals}/{name}.onnx', o, providers=['CPUExecutionProvider'])
    opened = (time.perf_counter() - start) * 1000
    for size in sizes:
        question = page(*size)
        best = np.inf
        for _ in range(runs):
            start = time.perf_counter()
            right = session.run(None, {session.get_inputs()[0].name: question})[0]
            best = min(best, (time.perf_counter() - start) * 1000)
        with tempfile.TemporaryDirectory() as t:
            question.tofile(t + '/in')
            done = subprocess.run([*program, f'{packed}/{name}.bin', t + '/in', t + '/out', threads, str(runs), *map(str, question.shape)], capture_output=True, text=True)
            told = done.stdout.strip()
            if done.returncode == 0:
                with open(t + '/out', 'rb') as f: data = f.read()
        ok = done.returncode == 0
        if ok:
            rank, = struct.unpack_from('<i', data)
            answer = np.frombuffer(data, '<f4', offset=4 + 4 * rank).reshape(struct.unpack_from(f'<{rank}i', data, 4))
            ok = answer.shape == right.shape
        if ok:
            off = np.abs(answer - right).max() / max(1, np.abs(right).max())
            ok = off < 1e-4 and (name != 'letters' or (answer.argmax(-1) == right.argmax(-1)).all())
            told = f'off by {off:.0e}; official: open {opened:.1f} ms, run {best:.1f} ms; ours: {told}'
        bad += not ok
        print('ok ' if ok else 'BAD', f'{name} {size[0]}x{size[1]}:', told or done.returncode, flush=True)
sys.exit(bad > 0)
