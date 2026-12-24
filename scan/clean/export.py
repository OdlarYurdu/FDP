"""The trained network as an ONNX file with 8-bit weights. Usage: export.py n.pt clean.onnx"""
import os,sys,torch,onnx; from net import Net; sys.path.insert(0,os.path.join(os.path.dirname(os.path.abspath(__file__)),'..')); from shrink import small
n=Net(); n.load_state_dict(torch.load(sys.argv[1])['n']); n.eval()
torch.onnx.export(n,torch.rand(1,3,640,640),sys.argv[2],input_names=['page'],output_names=['clean'],opset_version=17,dynamo=False,dynamic_axes={'page':{2:'h',3:'w'},'clean':{2:'h',3:'w'}})
onnx.save(small(onnx.load(sys.argv[2])),sys.argv[2])
