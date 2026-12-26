"""Adds the Bulgarian sounds to the sources of eSpeak NG. Run in their root; build.sh does it."""

# letter in Names.kt, its name inside eSpeak, vowel or consonant, what the natural voice is asked for (it reads the American table), what the small one is
SOUNDS = [
    ('ā', 'QA', 'v', 'a', 'ɑː'), ('ă', 'Qa', 'v', 'ɐ', 'ɐ'),            # а with the stress and without it
    ('ą', 'QY', 'v', 'ə', 'ɜː'), ('ė', 'Qy', 'v', 'ʌ', 'ʌ'),            # ъ
    ('ō', 'QO', 'v', 'ɔ', 'ɔ'), ('ŏ', 'Qo', 'v', 'o', 'ɔ'),             # о
    ('ē', 'QE', 'v', 'ɛ', 'ɛ'), ('ĕ', 'Qe', 'v', 'ɛ', 'ɛ'),             # е
    ('ī', 'QI', 'v', 'i', 'i'), ('ĭ', 'Qi', 'v', 'i', 'i'),             # и
    ('ū', 'QU', 'v', 'ʊ', 'uː'), ('ŭ', 'Qu', 'v', 'u', 'u'),            # у
    ('ŵ', 'Qb', 'c', 'b', 'b'), ('ŷ', 'Qv', 'c', 'v', 'v'), ('ĝ', 'Qg', 'c', 'ɡ', 'ɡ'), ('ď', 'Qd', 'c', 'd', 'd'), ('ż', 'Q3', 'c', 'ʒ', 'ʒ'), ('ź', 'Qz', 'c', 'z', 'z'),
    ('ĵ', 'Qj', 'c', 'j', 'j'), ('ķ', 'Qk', 'c', 'k', 'k'), ('ĺ', 'Ql', 'c', 'l', 'l'), ('ň', 'Qn', 'c', 'n', 'n'), ('ń', 'Qm', 'c', 'm', 'm'), ('ř', 'Qr', 'c', 'ɹ', 'ɹ'),
    ('ś', 'Qs', 'c', 's', 's'), ('ŝ', 'QS', 'c', 'ʃ', 'ʃ'), ('ť', 'Qt', 'c', 't', 't'), ('ĥ', 'Qh', 'c', 'h', 'h'), ('ł', 'Qp', 'c', 'p', 'p'), ('ŧ', 'Qf', 'c', 'f', 'f'),
    ('ĉ', 'QC', 'c', 'tʃ', 'tʃ'), ('ġ', 'QD', 'c', 'dʒ', 'dʒ'),
]
STRESS = 'ħ'                                                           # right before the vowel that carries it


def table(i):
    o = '\n\n// Bulgarian sounds for names, each with exactly one way of being asked for\n'
    for letter, name, kind, *ipa in SOUNDS:
        o += f'\nphoneme {name}\n  ' + ('vwl starttype #a endtype #a' if kind == 'v' else 'vcd alv nas') + f'\n  ipa {ipa[i]}\n' + ('  length 170\n  FMT(vowel/a)\n' if kind == 'v' else '  lengthmod 4\n') + 'endphoneme\n'
    return o


def add(path, text):
    s = open(path, encoding='utf8').read()
    assert 'Bulgarian sounds' not in s, 'they are in there already'
    open(path, 'w', encoding='utf8').write(s + text)


letters = [s[0] for s in SOUNDS] + [STRESS]
assert len(set(letters)) == len(letters) and len({s[1] for s in SOUNDS}) == len(SOUNDS)
add('phsource/ph_english', table(1))
add('phsource/ph_english_us', table(0))
add('phsource/ph_english_rp', table(1))
# grouped by their first byte, because eSpeak has room for only a few more groups
rules = '\n\n// Bulgarian sounds for names; the app writes them with letters that English does not have\n'
pairs = [(s[0], s[1]) for s in SOUNDS] + [(STRESS, "'")]
for first in sorted({l.encode()[0] for l, _ in pairs}):
    rules += f'.group 0x{first:x}\n' + ''.join(f'       {l}           {p}\n' for l, p in pairs if l.encode()[0] == first)
add('dictsource/en_rules', rules)
