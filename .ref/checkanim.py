import json, collections, os

root = r'E:\Temp\mi-verify\art\blockbench\animated'
names = ['medical_stabilization_chamber', 'medical_generator']

for name in names:
    p = os.path.join(root, name + '.bbmodel')
    with open(p, 'r', encoding='utf-8') as f:
        j = json.load(f)
    print('==', name)
    for i, t in enumerate(j.get('textures') or []):
        src = t.get('source') or ''
        info = {k: t.get(k) for k in ('namespace', 'path', 'internal', 'mode', 'render_mode', 'particle')}
        print('  tex', i, info, 'src_len=', len(src), 'is_data=', src.startswith('data:'))
    interp = collections.Counter()
    samples = []
    for a in (j.get('animations') or []):
        for aid, v in (a.get('animators') or {}).items():
            for kf in (v.get('keyframes') or []):
                k = kf.get('kf', kf)
                interp[k.get('interpolation', 'NONE')] += 1
                if len(samples) < 3:
                    samples.append({c: k.get(c) for c in ('channel', 'time', 'interpolation', 'data_points')})
    print('  interpolation:', dict(interp))
    for s in samples:
        dp = s.get('data_points')
        dplen = len(dp) if isinstance(dp, list) else -1
        print('  kf:', s.get('channel'), 't=', s.get('time'), s.get('interpolation'),
              'dp_len=', dplen, 'dp0=', (dp[0] if isinstance(dp, list) and dp else None))
