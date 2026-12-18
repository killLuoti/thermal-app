#!/usr/bin/env python3
"""把 TFLite 模型的所有 tensor shape_signature 清空（声明为全静态形状）。

背景：onnx2tf 的 flatbuffer_direct 导出会留下动态 shape_signature
（例如 [-1, 32, -1, -1]），TFLite GPU delegate 只支持静态张量，
会报 "Attempting to use a delegate that only supports static-sized tensors
with a graph that has dynamic-sized tensors" 并拒绝整个图。

用法：
  PYTHONPATH=/tmp/pylibs python3.12 staticize_tflite.py in.tflite out.tflite

依赖：ai-edge-litert（提供 schema_py_generated）、flatbuffers。
   pip install --target /tmp/pylibs ai-edge-litert flatbuffers

语义边界：清空 shape_signature 后模型不再声明输入尺寸可变；
换用不同的输入分辨率（或动态 batch）需要重新导出 ONNX（ultralytics
`YOLO(...).export(format='onnx', imgsz=N)`）→ onnx2tf → 再次运行本脚本。
"""
import sys
import flatbuffers
import ai_edge_litert.schema_py_generated as s


def staticize(src: str, dst: str) -> int:
    buf = open(src, 'rb').read()
    model = s.Model.GetRootAsModel(bytearray(buf), 0)
    obj = s.ModelT.InitFromObj(model)
    cleared = 0
    for sg in obj.subgraphs:
        for t in sg.tensors:
            if t.shapeSignature is not None and len(t.shapeSignature) > 0:
                t.shapeSignature = []
                cleared += 1
    b = flatbuffers.Builder(1024)
    off = obj.Pack(b)
    b.Finish(off, b"TFL3")
    open(dst, 'wb').write(bytes(b.Output()))
    return cleared


if __name__ == '__main__':
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(1)
    n = staticize(sys.argv[1], sys.argv[2])
    print(f"cleared shape_signature on {n} tensors -> {sys.argv[2]}")
