"""Kokoro for processors that can count in 16 bits: only the convolutions, which are most of the work, are computed that way;
everything delicate stays as it was. The weights are stored in 16 bits as well."""
import sys, numpy as np, onnx
from onnx import helper, numpy_helper, TensorProto as T
src, dst, kinds = sys.argv[1], sys.argv[2], set(sys.argv[3].split(','))
m = onnx.load(src); g = m.graph
init = {t.name: t for t in g.initializer}
uses = {}
for n in g.node:
    for i in n.input: uses[i] = uses.get(i, 0) + 1
half, casts_in, out, k = {}, {}, [], 0
def as_half(name):                                   # the 16-bit twin of a stored weight
    if name not in half:
        a = numpy_helper.to_array(init[name]); h = a.astype(np.float16); assert np.isfinite(h).all(), name
        g.initializer.append(numpy_helper.from_array(h, name + '__h')); half[name] = name + '__h'
    return half[name]
for n in g.node:
    if n.op_type in kinds and all(i in init and init[i].data_type == T.FLOAT for i in n.input[1:] if i):
        x = n.input[0]
        if x not in casts_in:
            casts_in[x] = x + '__in16'; out.append(helper.make_node('Cast', [x], [x + '__in16'], to=T.FLOAT16, name=x + '__down'))
        new = onnx.NodeProto(); new.CopyFrom(n); del new.input[:]
        new.input.extend([casts_in[x]] + [as_half(i) if i else '' for i in n.input[1:]])
        new.output[0] = n.output[0] + '__out16'; out.append(new)
        out.append(helper.make_node('Cast', [new.output[0]], [n.output[0]], to=T.FLOAT, name=n.output[0] + '__up')); k += 1
    else: out.append(n)
del g.node[:]; g.node.extend(out)
still = {i for n in g.node for i in n.input}
def subs(gr):
    for n in gr.node:
        for a in n.attribute:
            if a.type == onnx.AttributeProto.GRAPH:
                for x in a.g.node: still.update(x.input)
                still.update(o.name for o in a.g.output); subs(a.g)
subs(g)
casts, s = [], 0
for t in list(g.initializer):
    if t.name in half and t.name not in still: g.initializer.remove(t); continue
    if t.data_type != T.FLOAT: continue
    a = numpy_helper.to_array(t)
    if a.size < 256: continue
    h = a.astype(np.float16)
    if not np.isfinite(h).all(): continue
    g.initializer.remove(t); g.initializer.append(numpy_helper.from_array(h, t.name + '__s'))
    casts.append(helper.make_node('Cast', [t.name + '__s'], [t.name], to=T.FLOAT)); s += 1
nodes = list(g.node); del g.node[:]; g.node.extend(casts + nodes)
onnx.save(m, dst); print(dst.split('/')[-1], 'in 16 bits:', k, 'of', sorted(kinds), 'stored so:', s)
