"""Synthetic diagnostic for the CPU runtime's sigmoid endpoint rounding.
No music, weights, metadata, or user data required.
"""
import json, platform
import numpy as np
import onnx
from onnx import helper, TensorProto
import onnxruntime as ort

x = np.linspace(-100, 100, 1_000_003, dtype=np.float32)
g = helper.make_graph(
    [helper.make_node("Sigmoid", ["X"], ["Y"])], "sigmoid_sweep",
    [helper.make_tensor_value_info("X", TensorProto.FLOAT, [len(x)])],
    [helper.make_tensor_value_info("Y", TensorProto.FLOAT, [len(x)])],
)
m = helper.make_model(g, opset_imports=[helper.make_opsetid("", 13)], ir_version=8)
o = ort.SessionOptions()
o.intra_op_num_threads = 2
o.inter_op_num_threads = 1
s = ort.InferenceSession(m.SerializeToString(), sess_options=o, providers=["CPUExecutionProvider"])
y = s.run(["Y"], {"X": x})[0]
d = y.astype(np.float64)
ref = 1.0 / (1.0 + np.exp(-x.astype(np.float64)))
report = {
    "scope": "direct synthetic sigmoid; native CPU, not Android device validation",
    "architecture": platform.machine(),
    "runtime": ort.__version__,
    "values": len(y),
    "raw_min": float(d.min()),
    "raw_max": float(d.max()),
    "below_zero": int((d < 0).sum()),
    "above_one": int((d > 1).sum()),
    "nonfinite": int((~np.isfinite(d)).sum()),
    "max_reference_error": float(np.max(np.abs(d-ref))),
    "max_endpoint_overshoot": float(max(0, -d.min(), d.max()-1)),
}
print(json.dumps(report, indent=2), flush=True)
assert report["nonfinite"] == 0
assert report["max_endpoint_overshoot"] <= 1e-6
assert report["max_reference_error"] <= 1e-6
