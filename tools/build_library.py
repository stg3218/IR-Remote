"""Packs a Flipper-IRDB zip into app assets.

  python -I tools/build_library.py <irdb.zip> app/src/main/assets/lib [starter folder]

Writes <id>.ir per remote, index.tsv (id, category, brand, model), and power/<category>.ir: the distinct
power codes for the scanner, most widely shared first, each named with the ids of the remotes that use it.
Skips _Converted_, whose files come from other databases with their own licenses.
"""
import collections, glob, os, re, shutil, sys, zipfile

src, out = sys.argv[1], sys.argv[2]
starter = sys.argv[3] if len(sys.argv) > 3 else None
POWER = {'power', 'pwr', 'power on', 'power off', 'on', 'off', 'on/off', 'on off', 'power toggle', 'tv power',
         'power on/off', 'power on off', 'poweron', 'poweroff', 'onoff', 'standby', 'power/standby', 'start/stop'}
MERGE = {'KVMs': 'KVM', 'SuperSonic': 'Miscellaneous', 'SoundBars': 'Soundbars', 'ACs': 'Air conditioners',
         'Universal_TV_Remotes': 'Universal TV remotes'}

def codes(text):
    cur = None
    for line in text.splitlines():
        k, sep, v = line.strip().partition(':')
        if line.startswith('#') or not sep: continue
        k, v = k.strip().lower(), v.strip()
        if k == 'name':
            if cur: yield cur
            cur = {'name': v}
        elif cur is not None: cur[k] = v
    if cur: yield cur

def norm(n): return re.sub(r'[\s_-]+', ' ', n.strip().lower()).strip()
def clean(s): return re.sub(r'\s+', ' ', s.replace('_', ' ')).strip()

remotes = []
z = zipfile.ZipFile(src)
for n in sorted(z.namelist()):
    p = n.split('/')
    if not n.endswith('.ir') or p[1] == '_Converted_' or len(p) < 3: continue
    brand = clean(p[2]) if len(p) > 3 else 'Other'
    remotes.append((MERGE.get(p[1], clean(p[1])), brand, clean(p[-1][:-3]), z.read(n).decode('utf-8', 'replace')))

if starter:
    names = collections.defaultdict(set)
    for r in remotes:
        for c in codes(r[3]):
            if c.get('type') == 'parsed': names[c['protocol'], c['address'], c['command']].add(norm(c['name']))
    for f in sorted(glob.glob(starter + '/*/*.ir')):
        for c in codes(open(f).read()):
            print(os.path.basename(f), c['name'], '->', sorted(names[c['protocol'], c['address'], c['command']])[:6])

shutil.rmtree(out, ignore_errors=True); os.makedirs(out + '/power')
groups = collections.defaultdict(list)  # category -> [example, ids]
def same(a, b):
    if a.get('type') != b.get('type'): return False
    if a['type'] == 'parsed': return all(a.get(k) == b.get(k) for k in ('protocol', 'address', 'command'))
    x, y = a['_d'], b['_d']
    return len(x) == len(y) and all(abs(i - j) <= 0.25 * max(i, j) + 60 for i, j in zip(x, y))

with open(out + '/index.tsv', 'w', encoding='utf-8', newline='\n') as idx:
    for i, (cat, brand, model, text) in enumerate(remotes):
        open(f'{out}/{i}.ir', 'w', encoding='utf-8', newline='\n').write(text.replace('\r\n', '\n'))
        idx.write(f'{i}\t{cat}\t{brand}\t{model}\n')
        for c in codes(text):
            if norm(c['name']) not in POWER: continue
            if c.get('type') == 'raw':
                try: c['_d'] = [int(v) for v in c['data'].split()]
                except (KeyError, ValueError): continue
            elif c.get('type') != 'parsed': continue
            for g in groups[cat]:
                if same(g[0], c): g[1].add(i); break
            else: groups[cat].append((c, {i}))
for cat, gs in groups.items():
    gs.sort(key=lambda g: -len(g[1]))
    with open(f'{out}/power/{cat}.ir', 'w', encoding='utf-8', newline='\n') as f:
        for c, ids in gs:
            f.write('#\nname: ' + ','.join(map(str, sorted(ids))) + '\n')
            for k in ('type', 'protocol', 'address', 'command', 'frequency', 'duty_cycle', 'data'):
                if k in c: f.write(f'{k}: {c[k]}\n')
print(len(remotes), 'remotes;', {c: len(g) for c, g in groups.items()})
