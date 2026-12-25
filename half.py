"""The same model computed in 16-bit numbers wherever the processor can."""
import sys, onnx
from onnxconverter_common import float16
src,dst,block=sys.argv[1:4]
m=onnx.load(src)
ops=float16.DEFAULT_OP_BLOCK_LIST+[x for x in block.split(',') if x]
m2=float16.convert_float_to_float16(m,keep_io_types=True,op_block_list=ops,disable_shape_infer=False)
onnx.save(m2,dst)
import collections
print(dst,'nodes',len(m2.graph.node),'casts',sum(n.op_type=='Cast' for n in m2.graph.node))
