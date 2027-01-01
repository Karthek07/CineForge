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
import numpy as np
from onnx import numpy_helper as nh, helper as h, TensorProto as T
def half(name):
    """Weights as 16-bit numbers: half the file, the same picture (they are made 32-bit again when the model is opened)."""
    m = onnx.load(f"{d}/{name}"); g = m.graph; keep = []; cast = []
    for t in g.initializer:
        if t.data_type == T.FLOAT and np.prod(t.dims) > 256:
            keep.append(nh.from_array(np.clip(nh.to_array(t), -65504, 65504).astype(np.float16), t.name + "_h")); cast.append(h.make_node("Cast", [t.name + "_h"], [t.name], to=T.FLOAT))
        else: keep.append(t)
    nodes = cast + list(g.node); del g.initializer[:]; g.initializer.extend(keep); del g.node[:]; g.node.extend(nodes); onnx.save(m, f"{d}/{name}")
half("rvm50.onnx")
print("models ready")
