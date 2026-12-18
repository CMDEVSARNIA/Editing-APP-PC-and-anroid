"""Packs MediaPipe's selfie segmentation .tflite (Apache 2.0) into EditForge's small model format.

Format (big-endian): "EFSEG1", tensorCount, then per tensor: rank, dims..., constFlag(byte),
[fp16 bits as shorts when const]; opCount, then per op: code(byte), nIn, ins..., out, stride, pad, act.
DEQUANTIZE ops are folded away (their output tensor carries the fp16 weights).
Usage: python3 convert.py selfie_segmentation.tflite out.bin"""
import struct
import sys
import numpy as np
import tfl

CODES = {'CONV_2D': 1, 'DEPTHWISE_CONV_2D': 2, 'ADD': 3, 'MUL': 4, 'RELU': 5, 'HARD_SWISH': 6,
         'LOGISTIC': 7, 'AVERAGE_POOL_2D': 8, 'RESIZE_BILINEAR': 9, 'CUSTOM:Convolution2DTransposeBias': 10}

m = tfl.load(sys.argv[1])
T = m['tensors']
alias = {}
for o in m['ops']:
    if o['op'] == 'DEQUANTIZE':
        alias[o['outs'][0]] = o['ins'][0]
ops = [o for o in m['ops'] if o['op'] != 'DEQUANTIZE']
used = set(m['inputs']) | set(m['outputs'])
for o in ops:
    used.update(alias.get(i, i) for i in (o['ins'][:1] if o['op'] == 'RESIZE_BILINEAR' else o['ins']) if i >= 0)
    used.update(o['outs'])
order = sorted(used)
index = {t: k for k, t in enumerate(order)}
out = bytearray(b'EFSEG1')
out += struct.pack('>i', len(order))
for t in order:
    s = [int(d) for d in T[t]['shape']]
    out += struct.pack('>i', len(s)) + struct.pack('>%di' % len(s), *s)
    d = T[t]['data']
    if d is None:
        out += b'\0'
    else:
        assert d.dtype == np.float16
        out += b'\1' + d.astype('>f2').tobytes()
out += struct.pack('>ii', index[m['inputs'][0]], index[m['outputs'][0]])
out += struct.pack('>i', len(ops))
for o in ops:
    ins = [index[alias.get(i, i)] for i in (o['ins'][:1] if o['op'] == 'RESIZE_BILINEAR' else o['ins']) if i >= 0]
    opt = o['opt']
    out += struct.pack('>bi', CODES[o['op']], len(ins)) + struct.pack('>%di' % len(ins), *ins)
    out += struct.pack('>iiii', index[o['outs'][0]], opt.get('sw', 1), opt.get('pad', 0), opt.get('act', 0) or 0)
open(sys.argv[2], 'wb').write(out)
print(len(order), 'tensors', len(ops), 'ops', len(out), 'bytes')
