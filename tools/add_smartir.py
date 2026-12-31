"""Adds SmartIR (MIT, github.com/smartHomeHub/SmartIR) to the library that build_library.py made.

  python -I tools/add_smartir.py <smartir.zip> app/src/main/assets/lib

Run once, right after build_library.py. New remotes get the next free ids. Signals that are plain NEC,
Samsung32 or Sony are stored as such; the rest stay raw. Air conditioners get off, and cool and heat at a few temperatures.
"""
import base64, json, os, re, sys, zipfile

src, out = sys.argv[1], sys.argv[2]
KIND = {'Yamaha': 'Audio and Video Receivers', 'Onkyo': 'Audio and Video Receivers', 'JVC': 'Audio and Video Receivers',
        'Denon': 'Audio and Video Receivers', 'RME': 'Audio and Video Receivers', 'Cambridge Audio': 'Audio and Video Receivers',
        'Pioneer': 'Audio and Video Receivers', 'Logitech': 'Speakers', 'Edifier': 'Speakers', 'Kanto': 'Speakers',
        'Dialog': 'Speakers', 'JBL': 'Soundbars', 'Grundig': 'Soundbars', 'Epson': 'Projectors', 'OPTOMA': 'Projectors',
        'Pace': 'Cable Boxes', 'Silver': 'Cable Boxes', 'Sky': 'Cable Boxes', 'ZTE': 'Cable Boxes', 'Xiaomi': 'Streaming Devices'}
NAMES = {'off': 'Power off', 'on': 'Power on', 'power': 'Power', 'volumeUp': 'Vol up', 'volumeDown': 'Vol dn', 'mute': 'Mute',
         'nextChannel': 'Ch next', 'previousChannel': 'Ch prev', 'brighten': 'Brighter', 'dim': 'Dimmer'}

def near(a, b, t=0.3): return abs(a - b) <= t * b

def signal(v, enc):
    """-> (carrier, on/off microseconds) or None"""
    if isinstance(v, list): v = v[0] if v else ''
    if not isinstance(v, str) or not v.strip(): return None
    try:
        if enc == 'Raw':
            d = [abs(int(x)) for x in re.findall(r'-?\d+', v)]; hz = 38000
        elif enc == 'Pronto':
            w = [int(x, 16) for x in v.split()]; u = w[1] * 0.241246; n = (w[2] or w[3]) * 2
            d = [round(x * u) for x in w[4:4 + n]]; hz = round(1e6 / u)
        elif enc in ('Base64', 'Hex'):
            b = base64.b64decode(v + '=' * (-len(v) % 4)) if enc == 'Base64' else bytes.fromhex(v)
            if b[0] != 0x26: return None  # 0x26 is infrared; the others are radio
            end = 4 + b[2] + 256 * b[3]; i = 4; d = []; hz = 38000
            while i < min(end, len(b)):
                t = b[i]; i += 1
                if t == 0:
                    if i + 1 >= len(b): break
                    t = b[i] * 256 + b[i + 1]; i += 2
                d.append(round(t * 8192 / 269))
        else: return None
    except (ValueError, IndexError, ZeroDivisionError): return None
    if len(d) % 2 == 0: d = d[:-1]
    total = 0
    for i, t in enumerate(d):
        total += t
        if total > 1_900_000: d = d[:i]; break
    if len(d) % 2 == 0: d = d[:-1]
    return (hz, d) if len(d) >= 3 and all(t > 0 for t in d) else None

def decode(d):
    """The first frame as a known protocol, or None."""
    if len(d) >= 67 and near(d[1], 4500) and (near(d[0], 9000) or near(d[0], 4500)) and (len(d) == 67 or d[67] > 8000):
        v = 0
        for i in range(32):
            if not 250 < d[2 + 2 * i] < 900: return None
            gap = d[3 + 2 * i]
            if 1200 < gap < 2100: v |= 1 << i
            elif not 250 < gap < 900: return None
        a, b, c, e = (v >> s & 255 for s in (0, 8, 16, 24))
        if near(d[0], 4500): return ('Samsung32', a, c) if a == b and c ^ e == 255 else None
        return ('NEC', a, c) if a ^ b == 255 and c ^ e == 255 else ('NECext', a | b << 8, c | e << 8)
    if near(d[0], 2400, 0.15):
        bits = []; i = 1
        while i + 1 < len(d) and 350 < d[i] < 900:
            on = d[i + 1]
            if 350 < on < 850: bits.append(0)
            elif 950 < on < 1500: bits.append(1)
            else: return None
            i += 2
        name = {12: 'SIRC', 15: 'SIRC15', 20: 'SIRC20'}.get(len(bits))
        if name and (i >= len(d) or d[i] > 5000):
            v = sum(b << k for k, b in enumerate(bits)); return name, v >> 7, v & 127
    return None

def entry(sig):
    hz, d = sig; k = decode(d)
    if k:
        hx = lambda v: ' '.join('%02X' % (v >> s & 255) for s in (0, 8, 16, 24))
        return {'type': 'parsed', 'protocol': k[0], 'address': hx(k[1]), 'command': hx(k[2])}
    return {'type': 'raw', 'frequency': str(hz), 'duty_cycle': '0.330000', 'data': ' '.join(map(str, d))}

def flat(cmds, path=()):
    for k, v in cmds.items():
        if isinstance(v, dict): yield from flat(v, path + ((k,) if k not in ('sources', 'default') else ()))
        else: yield path + (k,), v

def pick_climate(j):
    c = j['commands']
    if 'off' in c: yield 'Power off', c['off']
    if isinstance(c.get('on'), str): yield 'Power on', c['on']
    for mode in ('cool', 'heat'):
        for t in ('18', '20', '22', '24', '26'):
            v = c.get(mode)
            if not isinstance(v, dict): break
            fan = 'auto' if 'auto' in v else next(iter(v), None); v = v.get(fan)
            if isinstance(v, dict) and t not in v: v = next((x for x in v.values() if isinstance(x, dict)), None)
            if isinstance(v, dict) and t in v: yield f'{mode.title()} {t}', v[t]

def codes(text):
    cur = None
    for line in text.splitlines():
        k, sep, v = line.strip().partition(':')
        if line.startswith('#') or not sep: continue
        if k == 'name':
            if cur: yield cur
            cur = {'name': v.strip()}
        elif cur is not None: cur[k] = v.strip()
    if cur: yield cur

def same(a, b):
    if a['type'] != b['type']: return False
    if a['type'] == 'parsed': return all(a[k] == b[k] for k in ('protocol', 'address', 'command'))
    x, y = ([int(v) for v in e['data'].split()] for e in (a, b))
    return len(x) == len(y) and all(abs(i - j) <= 0.25 * max(i, j) + 60 for i, j in zip(x, y))

def block(name, e): return f'#\nname: {name}\n' + ''.join(f'{k}: {e[k]}\n' for k in ('type', 'protocol', 'address', 'command', 'frequency', 'duty_cycle', 'data') if k in e)

index = open(out + '/index.tsv', encoding='utf-8').read().splitlines()
if any('\tSmartIR ' in l for l in index): sys.exit('SmartIR is already in this library; run build_library.py first.')
next_id = max(int(l.split('\t')[0]) for l in index) + 1
brands = {}
for l in index: brands.setdefault(l.split('\t')[2].lower(), l.split('\t')[2])
power = {}; added = {}; skipped = 0
z = zipfile.ZipFile(src)
for n in sorted(z.namelist()):
    m = re.search(r'/codes/(media_player|fan|light|climate)/(\d+)\.json$', n)
    if not m: continue
    try: j = json.loads(z.read(n).decode('utf-8-sig'))
    except ValueError: skipped += 1; continue
    kind, num = m.groups(); enc = j.get('commandsEncoding')
    brand = re.sub(r'\s+', ' ', j.get('manufacturer') or 'Other').strip().replace('Grunding', 'Grundig')
    models = [str(x) for x in j.get('supportedModels') or [] if x and 'unknown' not in str(x).lower()]
    cat = {'fan': 'Fans', 'light': 'LED Lighting', 'climate': 'Air conditioners'}.get(kind) or KIND.get(brand, 'TVs')
    if brand == 'Yamaha' and any('YAS' in x for x in models): cat = 'Soundbars'
    pairs = pick_climate(j) if kind == 'climate' else ((NAMES.get(p[-1]) or ' '.join(x if x[:1].isupper() else x[:1].upper() + x[1:] for x in p), v) for p, v in flat(j['commands']))
    found = {}
    for name, v in pairs:
        s = signal(v, enc)
        if s: found.setdefault(re.sub(r'[\s_]+', ' ', name).strip(), entry(s))
    if 'Power on' in found and 'Power off' in found and same(found['Power on'], found['Power off']):
        found = {('Power' if k == 'Power on' else k): v for k, v in found.items() if k != 'Power off'}
    if not found: skipped += 1; continue
    brand = brands.setdefault(brand.lower(), brand)
    model = re.sub(r'\s+', ' ', ', '.join(models[:3])) or 'remote'
    i = next_id; next_id += 1
    open(f'{out}/{i}.ir', 'w', encoding='utf-8', newline='\n').write('Filetype: IR signals file\nVersion: 1\n' + ''.join(block(k, e) for k, e in found.items()))
    index.append(f'{i}\t{cat}\t{brand}\t{model} (SmartIR {num})')
    added[cat] = added.get(cat, 0) + 1
    if cat not in power:
        f = f'{out}/power/{cat}.ir'
        power[cat] = [(c, set(map(int, c['name'].split(',')))) for c in codes(open(f, encoding='utf-8').read())] if os.path.exists(f) else []
    for k, e in found.items():
        if k not in ('Power', 'Power on', 'Power off'): continue
        hit = next((g for g in power[cat] if same(g[0], e)), None)
        if hit: hit[1].add(i)
        else: power[cat].append((e, {i}))
open(out + '/index.tsv', 'w', encoding='utf-8', newline='\n').write('\n'.join(index) + '\n')
for cat, gs in power.items():
    gs.sort(key=lambda g: -len(g[1]))
    open(f'{out}/power/{cat}.ir', 'w', encoding='utf-8', newline='\n').write(''.join(block(','.join(map(str, sorted(ids))), e) for e, ids in gs))
print('added', sum(added.values()), added, 'skipped', skipped)
