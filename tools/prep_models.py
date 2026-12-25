"""Makes the AI models loadable by OpenCV DNN on the phone: fixed input sizes + constant folding."""
import sys, onnx
from onnxsim import simplify
d = sys.argv[1]
m = onnx.load(f"{d}/realesr_x4v3.onnx")
m, ok = simplify(m, overwrite_input_shapes={"input": [1, 3, 256, 256]}); assert ok
onnx.save(m, f"{d}/realesr_x4v3.onnx")
m = onnx.load(f"{d}/migan.onnx")
m, ok = simplify(m, overwrite_input_shapes={"image": [1, 3, 512, 512], "mask": [1, 1, 512, 512]}); assert ok
onnx.save(m, f"{d}/migan.onnx")
print("models ready")
