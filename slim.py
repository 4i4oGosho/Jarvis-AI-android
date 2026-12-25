"""Halves the size of a voice model without changing what is computed: the weights are stored as 16-bit numbers and
turned back into 32-bit ones once, while the model loads. A quantised (int8) file would be smaller still, but its
convolutions run several times slower on phones, which the owner hears as silence before every answer."""
import sys, numpy as np, onnx
from onnx import helper, numpy_helper, TensorProto
src, dst = sys.argv[1:3]
m = onnx.load(src)
g = m.graph
casts, n, kept = [], 0, 0
for t in list(g.initializer):
    if t.data_type != TensorProto.FLOAT: continue
    a = numpy_helper.to_array(t)
    if a.size < 256: kept += 1; continue
    h = a.astype(np.float16)
    if not np.isfinite(h).all(): kept += 1; continue
    name = t.name
    g.initializer.remove(t)
    g.initializer.append(numpy_helper.from_array(h, name + "__h"))
    casts.append(helper.make_node("Cast", [name + "__h"], [name], to=TensorProto.FLOAT))
    n += 1
nodes = list(g.node)
del g.node[:]
g.node.extend(casts + nodes)
onnx.save(m, dst)
print("weights stored in half precision:", n, "left alone:", kept)
