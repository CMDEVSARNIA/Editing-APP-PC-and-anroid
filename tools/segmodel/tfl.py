"""Reads MediaPipe's selfie segmentation .tflite into a plain op list (used by convert.py and ref.py)."""
import struct
import numpy as np
import tflite

NAMES = {v: k for k, v in tflite.BuiltinOperator.__dict__.items() if not k.startswith('_')}
DT = {0: np.float32, 1: np.float16, 2: np.int32, 3: np.uint8, 4: np.int64}


def load(path):
    buf = open(path, 'rb').read()
    m = tflite.Model.GetRootAsModel(buf, 0)
    g = m.Subgraphs(0)
    tensors = []
    for i in range(g.TensorsLength()):
        t = g.Tensors(i)
        b = m.Buffers(t.Buffer())
        data = None
        if b.DataLength() > 0:
            data = np.frombuffer(b.DataAsNumpy().tobytes(), dtype=DT[t.Type()]).reshape(t.ShapeAsNumpy() if t.ShapeLength() else ())
        tensors.append(dict(name=t.Name().decode(), shape=list(t.ShapeAsNumpy()) if t.ShapeLength() else [], type=t.Type(), data=data))
    ops = []
    for i in range(g.OperatorsLength()):
        o = g.Operators(i)
        oc = m.OperatorCodes(o.OpcodeIndex())
        code = max(oc.BuiltinCode(), oc.DeprecatedBuiltinCode())
        name = NAMES.get(code, str(code))
        if name == 'CUSTOM':
            name = 'CUSTOM:' + oc.CustomCode().decode()
        ins = [int(x) for x in o.InputsAsNumpy()]
        outs = [int(x) for x in o.OutputsAsNumpy()]
        opt = {}
        bo = o.BuiltinOptions()
        def tab(cls):
            x = cls(); x.Init(bo.Bytes, bo.Pos); return x
        if name == 'CONV_2D':
            x = tab(tflite.Conv2DOptions)
            opt = dict(pad=x.Padding(), sw=x.StrideW(), sh=x.StrideH(), dw=x.DilationWFactor(), dh=x.DilationHFactor(), act=x.FusedActivationFunction())
        elif name == 'DEPTHWISE_CONV_2D':
            x = tab(tflite.DepthwiseConv2DOptions)
            opt = dict(pad=x.Padding(), sw=x.StrideW(), sh=x.StrideH(), dw=x.DilationWFactor(), dh=x.DilationHFactor(), act=x.FusedActivationFunction(), mult=x.DepthMultiplier())
        elif name in ('ADD', 'MUL'):
            x = tab(tflite.AddOptions if name == 'ADD' else tflite.MulOptions)
            opt = dict(act=x.FusedActivationFunction())
        elif name == 'AVERAGE_POOL_2D':
            x = tab(tflite.Pool2DOptions)
            opt = dict(pad=x.Padding(), sw=x.StrideW(), sh=x.StrideH(), fw=x.FilterWidth(), fh=x.FilterHeight(), act=x.FusedActivationFunction())
        elif name == 'RESIZE_BILINEAR':
            x = tab(tflite.ResizeBilinearOptions)
            opt = dict(align=x.AlignCorners(), half=x.HalfPixelCenters())
        elif name.startswith('CUSTOM'):
            raw = bytes(o.CustomOptionsAsNumpy().tobytes())
            pad, sw, sh = struct.unpack('<iii', raw[:12])
            opt = dict(pad=pad, sw=sw, sh=sh, raw=raw.hex())
        ops.append(dict(op=name, ins=ins, outs=outs, opt=opt))
    return dict(tensors=tensors, ops=ops, inputs=[int(g.Inputs(i)) for i in range(g.InputsLength())],
                outputs=[int(g.Outputs(i)) for i in range(g.OutputsLength())])
