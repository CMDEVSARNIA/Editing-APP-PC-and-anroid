"""Numpy reference executor for the selfie segmentation graph; the Kotlin interpreter is checked against it.
Usage: python3 ref.py model.tflite image.png out_mask.png"""
import sys
import numpy as np
from PIL import Image
import tfl


def same_pad(n, k, s):
    out = -(-n // s)
    total = max((out - 1) * s + k - n, 0)
    return out, total // 2, total - total // 2


def conv(x, w, b, s, pad, depthwise=False):
    # x [H,W,C]; w [oc,kh,kw,ic] or depthwise [1,kh,kw,C]
    H, W, C = x.shape
    kh, kw = w.shape[1], w.shape[2]
    if pad == 0:
        oh, pt, pb = same_pad(H, kh, s)
        ow, pl, pr = same_pad(W, kw, s)
    else:
        oh, pt, pb = (H - kh) // s + 1, 0, 0
        ow, pl, pr = (W - kw) // s + 1, 0, 0
    xp = np.pad(x, ((pt, pb), (pl, pr), (0, 0)))
    oc = C if depthwise else w.shape[0]
    out = np.zeros((oh, ow, oc), np.float32)
    for i in range(kh):
        for j in range(kw):
            patch = xp[i:i + (oh - 1) * s + 1:s, j:j + (ow - 1) * s + 1:s, :]
            if depthwise:
                out += patch * w[0, i, j, :]
            else:
                out += patch @ w[:, i, j, :].T
    return out + b


def resize(x, oh, ow):
    H, W, C = x.shape
    ys = np.clip((np.arange(oh) + 0.5) * H / oh - 0.5, 0, None)
    xs = np.clip((np.arange(ow) + 0.5) * W / ow - 0.5, 0, None)
    y0 = np.floor(ys).astype(int); x0 = np.floor(xs).astype(int)
    y1 = np.minimum(y0 + 1, H - 1); x1 = np.minimum(x0 + 1, W - 1)
    fy = (ys - y0)[:, None, None]; fx = (xs - x0)[None, :, None]
    a = x[y0][:, x0]; b = x[y0][:, x1]; c = x[y1][:, x0]; d = x[y1][:, x1]
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy


def transpose_conv(x, w, b, s):
    # w [oc,kh,kw,ic]; kernel == stride here so outputs don't overlap
    H, W, C = x.shape
    oc, kh, kw, _ = w.shape
    assert kh == s and kw == s
    out = np.zeros((H * s, W * s, oc), np.float32)
    for i in range(kh):
        for j in range(kw):
            out[i::s, j::s, :] = x @ w[:, i, j, :].T
    return out + b


def act(x, a):
    if a == 1: return np.maximum(x, 0)
    if a == 3: return np.clip(x, 0, 6)
    assert a in (0, None), a
    return x


def run(m, img, hook=None):
    T = m['tensors']
    v = {}
    for i, t in enumerate(T):
        if t['data'] is not None:
            v[i] = t['data'].astype(np.float32)
    v[m['inputs'][0]] = img
    for o in m['ops']:
        op, ins, opt = o['op'], o['ins'], o['opt']
        g = lambda k: v[ins[k]]
        if op == 'DEQUANTIZE': r = g(0)
        elif op == 'CONV_2D': r = act(conv(g(0)[0], g(1), g(2), opt['sw'], opt['pad'])[None], opt['act'])
        elif op == 'DEPTHWISE_CONV_2D': r = act(conv(g(0)[0], g(1), g(2), opt['sw'], opt['pad'], True)[None], opt['act'])
        elif op == 'RELU': r = np.maximum(g(0), 0)
        elif op == 'HARD_SWISH': x = g(0); r = x * np.clip(x + 3, 0, 6) / 6
        elif op == 'LOGISTIC': r = 1 / (1 + np.exp(-g(0)))
        elif op == 'ADD': r = act(g(0) + g(1), opt['act'])
        elif op == 'MUL': r = act(g(0) * g(1), opt['act'])
        elif op == 'AVERAGE_POOL_2D':
            x = g(0); assert opt['fh'] == x.shape[1] and opt['fw'] == x.shape[2]
            r = x.mean(axis=(1, 2), keepdims=True)
        elif op == 'MEAN': r = g(0).mean(axis=(1, 2), keepdims=True)
        elif op == 'RESIZE_BILINEAR':
            sh = T[o['outs'][0]]['shape']; r = resize(g(0)[0], sh[1], sh[2])[None]
        elif op == 'CUSTOM:Convolution2DTransposeBias':
            r = transpose_conv(g(0)[0], g(1), g(2), opt['sw'])[None]
        else: raise ValueError(op)
        v[o['outs'][0]] = r.astype(np.float32)
        if hook: hook(o, v[o['outs'][0]])
    return v[m['outputs'][0]]


if __name__ == '__main__':
    m = tfl.load(sys.argv[1])
    shp = m['tensors'][m['inputs'][0]]['shape']
    im = Image.open(sys.argv[2]).convert('RGB').resize((shp[2], shp[1]), Image.BILINEAR)
    x = (np.asarray(im, np.float32) / 255.0)[None]
    y = run(m, x)[0, :, :, 0]
    print('out range', y.min(), y.max(), 'mean', y.mean())
    Image.fromarray((np.clip(y, 0, 1) * 255).astype(np.uint8)).save(sys.argv[3])
