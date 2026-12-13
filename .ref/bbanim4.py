import json, glob, os, collections, sys

roots = [r'E:\Temp\mi-verify\art\blockbench\animated', r'E:\surgery-instruments-1.21.1']
files = []
for r in roots:
    if os.path.isdir(r):
        files += glob.glob(os.path.join(r, '**', '*.bbmodel'), recursive=True)

chan = collections.Counter()
inter = collections.Counter()
kfkeys = collections.Counter()
ashape = collections.Counter()
atype = collections.Counter()
ankeys = collections.Counter()
lens = []
for p in files:
    try:
        with open(p, 'r', encoding='utf-8') as f:
            j = json.load(f)
    except Exception as e:
        continue
    an = j.get('animations')
    if not an:
        continue
    for a in an:
        if not isinstance(a, dict):
            continue
        for k, v in a.items():
            ankeys[k] += 1
        anims = a.get('animators')
        if anims is None:
            continue
        ashape['array' if isinstance(anims, list) else 'object'] += 1
        mx = 0
        items = anims if isinstance(anims, list) else list(anims.values())
        for x in items:
            if not isinstance(x, dict):
                continue
            atype[x.get('type', '?')] += 1
            for k in x:
                ankeys['animator.' + k] += 1
            kfs = x.get('keyframes')
            if isinstance(kfs, list):
                for k in kfs:
                    kf = k.get('kf') if isinstance(k, dict) and 'kf' in k else k
                    if not isinstance(kf, dict):
                        continue
                    c = kf.get('channel', '?')
                    chan[c] += 1
                    inter[kf.get('interpolation', 'none')] += 1
                    for kk in kf:
                        kfkeys[kk] += 1
                    t = kf.get('time', 0) or 0
                    mx = max(mx, t)
            elif isinstance(kfs, dict):
                for cn, arr in kfs.items():
                    chan[cn] += len(arr) if isinstance(arr, list) else 0
                    if not isinstance(arr, list):
                        continue
                    for kf in arr:
                        if not isinstance(kf, dict):
                            continue
                        inter[kf.get('interpolation', 'none')] += 1
                        for kk in kf:
                            kfkeys[kk] += 1
                        mx = max(mx, kf.get('time', 0) or 0)
        lens.append((os.path.basename(p), a.get('name'), a.get('length'), mx))

print('files', len(files))
print('animators shape', dict(ashape))
print('animator type', dict(atype))
print('animation keys', dict(ankeys))
print('channels', dict(chan))
print('interp', dict(inter))
print('kf keys', dict(kfkeys))
print('--- length vs maxkeytime (first 25) ---')
for n in lens[:25]:
    print(n)
