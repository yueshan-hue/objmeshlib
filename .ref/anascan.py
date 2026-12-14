import json, glob, os

root = r'E:\Temp\mi-verify\art\blockbench\animated'

def count_groups(nodes):
    n = 0
    for x in nodes:
        if isinstance(x, dict):
            n += 1
            n += count_groups(x.get('children') or [])
    return n

for p in sorted(glob.glob(os.path.join(root, '*.bbmodel'))):
    try:
        with open(p, 'r', encoding='utf-8') as f:
            j = json.load(f)
    except Exception as e:
        print(os.path.basename(p), 'PARSE FAIL', e)
        continue
    meta = j.get('meta') or {}
    elems = j.get('elements') or []
    outliner = j.get('outliner') or []
    tex = j.get('textures') or []
    internal = sum(1 for t in tex if isinstance(t, dict) and not t.get('namespace') and not t.get('path'))
    print('==', os.path.basename(p), round(os.path.getsize(p) / 1024), 'KB',
          'fmt=', meta.get('model_format'), 'elements=', len(elems),
          'groups=', count_groups(outliner), 'tex=', len(tex), 'internal=', internal)
    for a in (j.get('animations') or []):
        if not isinstance(a, dict):
            continue
        animators = a.get('animators')
        items = animators if isinstance(animators, list) else list((animators or {}).values())
        kfs = 0
        mx = 0.0
        chans = {}
        for v in items:
            if not isinstance(v, dict):
                continue
            for kf in (v.get('keyframes') or []):
                k = kf.get('kf') if isinstance(kf, dict) and 'kf' in kf else kf
                if not isinstance(k, dict):
                    continue
                kfs += 1
                try:
                    mx = max(mx, float(k.get('time') or 0))
                except (TypeError, ValueError):
                    pass
                c = k.get('channel', '?')
                chans[c] = chans.get(c, 0) + 1
        print('   anim:', a.get('name'), 'len=', a.get('length'), 'loop=', a.get('loop'),
              'snapping=', a.get('snapping'), 'animators=', len(items), 'kfs=', kfs,
              'maxT=', round(mx, 2), chans)
