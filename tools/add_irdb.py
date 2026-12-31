"""Adds probonopd/irdb to the library that build_library.py made (run after add_smartir.py).

  python -I tools/add_irdb.py <irdb.zip> <library folder>

irdb's license: tell the project about the app first (open an issue), show its notice in the app, and
give up to three free copies on request. https://github.com/probonopd/irdb/blob/master/LICENSE.md
Rows hold protocol numbers, not recordings. Protocols without a known timing here are left out and counted.
"""
import collections, csv, io, os, re, sys, zipfile

def bits(v, n, msb=False): return [v >> i & 1 for i in (range(n - 1, -1, -1) if msb else range(n))]
def dist(u, zero, one, seq, lead=(), mark=1):
    d = [x * u for x in lead]
    for b in seq: d += [mark * u, (one if b else zero) * u]
    return d + [mark * u]
def hx(v): return ' '.join('%02X' % (v >> k & 255) for k in (0, 8, 16, 24))
def parsed(p, a, c): return {'type': 'parsed', 'protocol': p, 'address': hx(a), 'command': hx(c)}
def raw(hz, d): return {'type': 'raw', 'frequency': str(hz), 'duty_cycle': '0.330000', 'data': ' '.join(str(round(x)) for x in d)}
def bytes48(b): return dist(432, 1, 3, sum((bits(x, 8) for x in b), []), (8, 4))

def biphase(u, runs):
    out = []; last = 0
    for on, n in runs:
        if not out and not on: continue
        if out and on == last: out[-1] += n * u
        else: out.append(n * u)
        last = on
    return out if last else out[:-1]

def encode(proto, D, S, F):
    p = proto.lower()
    if p in ('nec', 'nec1', 'nec2'):
        if S < 0 or S == 255 - D: return parsed('NEC', D, F)
        return parsed('NECext', D | S << 8, F | (255 - F) << 8)
    if p in ('necx1', 'necx2'):
        if S < 0 or S == D: return parsed('Samsung32', D, F)
        return raw(38000, dist(560, 1, 3, bits(D, 8) + bits(S, 8) + bits(F, 8) + bits(255 - F, 8), (8, 8)))
    if p == 'rc5' and D < 32 and F < 128: return parsed('RC5' if F < 64 else 'RC5X', D, F)
    if p == 'rc6': return parsed('RC6', D, F)
    if p in ('jvc', 'jvc{2}') and S < 0: return parsed('JVC', D, F)
    if p == 'sony12' and D < 32 and F < 128: return parsed('SIRC', D, F)
    if p == 'sony15' and F < 128: return parsed('SIRC15', D, F)
    if p == 'sony20' and D < 32 and F < 128 and S >= 0: return parsed('SIRC20', D | S << 5, F)
    if p == 'panasonic':
        S = max(S, 0)
        if D & 15 == 0: return parsed('Kaseikyo', (F >> 6) << 24 | 0x2002 << 8 | (D >> 4) << 4 | S & 15, (F & 63) << 4 | S >> 4)
        return raw(37000, bytes48([2, 32, D, S, F, D ^ S ^ F]))
    if p == 'fujitsu' and S >= 0: return raw(37000, bytes48([20, 99, 0, D, S, F]))
    if p == 'denon-k' and 0 <= S < 16 and D < 16: return raw(37000, bytes48([84, 50, D << 4, S | (F & 15) << 4, F >> 4, D << 4 ^ (S | (F & 15) << 4) ^ F >> 4]))
    if p in ('denon', 'sharp') and D < 32:
        x, y = (0, 3) if p == 'denon' else (1, 2)
        a = dist(264, 3, 7, bits(D, 5) + bits(F, 8) + bits(x, 2)); b = dist(264, 3, 7, bits(D, 5) + bits(255 - F, 8) + bits(y, 2))
        return raw(38000, a + [165 * 264] + b)
    if p == 'mitsubishi':
        a = dist(300, 3, 7, bits(D, 8) + bits(F, 8)); return raw(32600, a + [80 * 300] + a)
    if p == 'aiwa' and 0 <= S < 32: return raw(38000, dist(550, 1, 3, bits(D, 8) + bits(S, 5) + bits(255 - D, 8) + bits(31 - S, 5) + bits(F, 8) + bits(255 - F, 8), (16, 8)))
    if p == 'pioneer':
        if S < 0: return parsed('Pioneer', D, F)
        a = dist(564, 1, 3, bits(D, 8) + bits(S, 8) + bits(F, 8) + bits(255 - F, 8), (16, 8)); return raw(40000, a + [78 * 564 / 2] + a)
    if p in ('rca', 'rca-38') and D < 16:
        return raw(58000 if p == 'rca' else 38700, dist(460, 2, 4, bits(D, 4, 1) + bits(F, 8, 1) + bits(15 - D, 4, 1) + bits(255 - F, 8, 1), (8, 8)))
    if p == 'panasonic_old' and D < 32 and F < 64: return raw(57600, dist(833, 1, 3, bits(D, 5) + bits(F, 6) + bits(31 - D, 5) + bits(63 - F, 6), (4, 4)))
    if p == 'proton':
        d = dist(500, 1, 3, bits(D, 8), (16, 8)) + [8 * 500] + dist(500, 1, 3, bits(F, 8)); return raw(38500, d)
    if p == 'g.i.cable' and D < 16: return raw(38700, dist(490, 4.5, 9, bits(F, 8) + bits(D, 4) + bits(-(D + (F & 15) + (F >> 4)) & 15, 4), (18, 9)))
    if p == 'mce' and D < 128 and S >= 0:
        one = lambda b, n=1: [(b, n), (1 - b, n)]
        runs = [(1, 6), (0, 2)] + sum((one(b) for b in [1, 1, 1, 0]), []) + one(0, 2)
        for b in bits(128, 8, 1) + bits(S, 8, 1) + [0] + bits(D, 7, 1) + bits(F, 8, 1): runs += one(b)
        return raw(36000, biphase(444, runs))
    return None

KINDS = [(r'projector|projection|ILA', 'Projectors'), (r'LCD TV|plasma tv', 'TVs'), (r'lift|drapery|matrix|switch|control(?! remote)|relay|scaler|doubler|video processor|router', 'Switchers and Controllers'),
         (r'plasma|monitor|display|\blcd\b|signage', 'Monitors'), (r'blu-?ray', 'Blu-Ray'), (r'\bVCR|D-VHS', 'VCR'), (r'DVB|TV ?tuner', 'DVB-T'),
         (r'sat\b|satell?ite|DSS|cable|DVR|PVR|tivo|set.?top|DTH|digital receiver|HDTV (receiver|tuner)|receiver (HD|SD)', 'Cable Boxes'),
         (r'laser', 'Laserdisc'), (r'mini-?disc|\bMD\b', 'MiniDisc'), (r'DVD', 'DVD Players'), (r'\bCD\b|\bCD-|SACD|\bcrcd\b', 'CD Players'), (r'cassette|tape|\bDAT\b', 'Tape Decks'),
         (r'soundbar|sound projector', 'Soundbars'), (r'receiver|ampli|\bamp\b|surround|tuner|processor|zone|stereo|DSP|karaoke|hifi|system|audio|radio|boombox', 'Audio and Video Receivers'),
         (r'speaker|subwoofer', 'Speakers'), (r'light|\bDMX\b', 'LED Lighting'), (r'air cond', 'Air conditioners'), (r'\bfan\b', 'Fans'), (r'game', 'Consoles'),
         (r'camera|camcorder|\bcam\b', 'Cameras'), (r'ipod|mp3|media|music|jukebox|\bpc\b|computer', 'Multimedia'), (r'\btv\b|television', 'TVs')]
def kind(t):
    t = t.replace('_', ' ')
    return next((c for r, c in KINDS if re.search(r, t, re.I)), 'Miscellaneous')

ALIAS = {'volumeup': 'Vol up', 'vol+': 'Vol up', 'volume+': 'Vol up', 'volup': 'Vol up', 'volumedown': 'Vol dn', 'vol-': 'Vol dn', 'volume-': 'Vol dn', 'voldown': 'Vol dn', 'voldn': 'Vol dn',
         'mute': 'Mute', 'muting': 'Mute', 'channelup': 'Ch next', 'channel+': 'Ch next', 'ch+': 'Ch next', 'channeldown': 'Ch prev', 'channel-': 'Ch prev', 'ch-': 'Ch prev',
         'power': 'Power', 'powertoggle': 'Power', 'poweron/off': 'Power', 'on/off': 'Power', 'standby': 'Power', 'standby/on': 'Power', 'power/standby': 'Power', 'pwr': 'Power', 'poweronoff': 'Power', 'onoff': 'Power',
         'powertog': 'Power', 'poweron': 'Power on', 'poweroff': 'Power off', 'on': 'Power on', 'off': 'Power off'}
POWER = {'Power', 'Power on', 'Power off'}
def label(n, F):
    n = re.sub(r'\s+', ' ', re.sub(r'^(KEY|BTN)_', '', n.strip(), flags=re.I).replace('_', ' ')).strip()
    return ALIAS.get(n.lower().replace(' ', ''), n) or f'Code {F}'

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
def key(e): return tuple(e.get(k) for k in ('type', 'protocol', 'address', 'command', 'frequency', 'data'))
def nums(e):
    if '_d' not in e: e['_d'] = [int(v) for v in e['data'].split()]
    return e['_d']
def same(a, b):
    x, y = nums(a), nums(b)
    return len(x) == len(y) and all(abs(i - j) <= 0.25 * max(i, j) + 60 for i, j in zip(x, y))
def block(name, e): return f'#\nname: {name}\n' + ''.join(f'{k}: {e[k]}\n' for k in ('type', 'protocol', 'address', 'command', 'frequency', 'duty_cycle', 'data') if k in e)

def main(src, out):
    index = open(out + '/index.tsv', encoding='utf-8').read().splitlines()
    if any('(irdb ' in l for l in index): sys.exit('irdb is already in this library; rebuild it first.')
    i = max(int(l.split('\t')[0]) for l in index) + 1
    brands = {}
    for l in index: brands.setdefault(l.split('\t')[2].lower(), l.split('\t')[2])
    power = {}; left = collections.Counter(); used = 0; added = collections.Counter()
    z = zipfile.ZipFile(src)
    for n in sorted(z.namelist()):
        p = n.split('/')
        if len(p) != 5 or p[1] != 'codes' or not n.endswith('.csv'): continue
        found = {}
        for r in csv.reader(io.StringIO(z.read(n).decode('utf-8', 'replace'))):
            try: D, S, F = (int(x) for x in r[2:5])
            except ValueError: continue
            e = encode(r[1].strip(), D, S, F) if 0 <= D < 256 and -1 <= S < 256 and 0 <= F < 256 else None
            if not e: left[r[1]] += 1; continue
            used += 1
            name = base = label(r[0], F); k = 2
            while name in found and key(found[name]) != key(e): name = f'{base} {k}'; k += 1
            found[name] = e
        if not found: continue
        cat = kind(p[3]); brand = re.sub(r'\s+', ' ', p[2]).strip(); brand = brands.setdefault(brand.lower(), brand)
        what = re.sub(r'\s+', ' ', re.sub(r'^Unknown[_ ]?', '', p[3]).replace('_', ' ')).strip() or 'remote'
        open(f'{out}/{i}.ir', 'w', encoding='utf-8', newline='\n').write('Filetype: IR signals file\nVersion: 1\n' + ''.join(block(k, e) for k, e in found.items()))
        index.append(f'{i}\t{cat}\t{brand}\t{what} (irdb {p[4][:-4].replace(",-1", "")})'); added[cat] += 1
        if cat not in power:
            f = f'{out}/power/{cat}.ir'; power[cat] = {}
            if os.path.exists(f):
                for c in codes(open(f, encoding='utf-8').read()): power[cat][key(c)] = (c, set(map(int, c['name'].split(','))))
        for name, e in found.items():
            if re.sub(r' \d+$', '', name) not in POWER: continue
            g = power[cat].get(key(e)) or (e['type'] == 'raw' and next((g for g in power[cat].values() if g[0]['type'] == 'raw' and same(g[0], e)), None))
            if g: g[1].add(i)
            else: power[cat][key(e)] = (e, {i})
        i += 1
    open(out + '/index.tsv', 'w', encoding='utf-8', newline='\n').write('\n'.join(index) + '\n')
    for cat, gs in power.items():
        open(f'{out}/power/{cat}.ir', 'w', encoding='utf-8', newline='\n').write(''.join(block(','.join(map(str, sorted(ids))), e) for e, ids in sorted(gs.values(), key=lambda g: -len(g[1]))))
    print('added', sum(added.values()), 'remotes,', used, 'codes;', dict(added.most_common()))
    print('left out', sum(left.values()), 'codes:', dict(left.most_common(14)))

if __name__ == '__main__': main(sys.argv[1], sys.argv[2])
