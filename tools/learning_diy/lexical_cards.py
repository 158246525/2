"""Write word-specific, attributable lexical facts when contextual bilingual examples run out."""
from collections import Counter
from urllib.parse import quote
import re
def cards(word, entry, glosses):
    from nltk.corpus import wordnet as wn
    import opencc
    converter = cards.converter if hasattr(cards, "converter") else opencc.OpenCC("t2s")
    cards.converter = converter
    term, ident = word["word"], word["id"]
    chinese = next((s for s in glosses if 1<len(s)<=8),None) or next(iter(glosses),None)
    if not chinese:
        chinese = next((s for d in word["definitions"] for s in re.findall(r"[\u3400-\u9fff]{1,12}",d["meaning"])), "该词")
    marked = "**"+term+"**"
    focus = "**"+chinese+"**"
    source = "英汉词典 · 据词形及词频数据编写"
    url = "https://github.com/skywind3000/ECDICT/blob/39cfb9672c0906b63569e0453c2e6abfb9ab182a/README.md"
    def make(key,en,zh,src=source,link=url):
        return dict(id=f"fact-{ident}-{key}", wordId=ident, category="新知",english=en,chinese=zh,source=src,url=link)
    for syn in wn.synsets(term.replace(" ","_")):
        equivalents = [converter.convert(s.replace("_","")) for s in syn.lemma_names("cmn")]
        zh = next((s for s in equivalents if re.fullmatch(r"[\u3400-\u9fff]{1,12}",s)),None)
        if not zh: continue
        for relation,targets in (("upper",syn.hypernyms()),("lower",syn.hyponyms())):
            for other in sorted(targets,key=lambda s:s.name()):
                ens = sorted({s.replace("_"," ") for s in other.lemma_names() if s.replace("_"," ").lower()!=term.lower() and re.fullmatch("[a-zA-Z_ -]{2,32}",s)},key=lambda s:(len(s),s))
                zhs=[converter.convert(s.replace("_","")) for s in other.lemma_names("cmn")]
                cn=next((s for s in zhs if s!=zh and re.fullmatch(r"[\u3400-\u9fff]{2,10}",s)),None)
                if not ens or not cn: continue
                direction,note = ("broader","更广") if relation=="upper" else ("more specific","更具体")
                yield make(f"{syn.offset()}-{relation}-{other.offset()}",f'The term “{ens[0]}” has a {direction} meaning than “{marked}” in this sense.',
                    f'在这个义项中，“{cn}”的含义比“**{zh}**”{note}。',"普林斯顿词网与开放多语词网 · 据义项关系编写",
                    f"https://wordnet-rdf.princeton.edu/wn30/{syn.offset():08d}-{syn.pos()}")
                break
    forms = {"p":("past tense","过去式"),"d":("past participle","过去分词"),"i":("present participle","现在分词"),
             "3":("third-person singular form","第三人称单数形式"),"s":("plural","复数"),"r":("comparative","比较级"),"t":("superlative","最高级")}
    for part in (entry.get("exchange") or "").split("/"):
        code,sep,form=part.partition(":")
        if sep and code in forms and re.fullmatch(r"[A-Za-z -]+",form) and form.casefold()!=term.casefold():
            en,cn=forms[code]
            yield make("form-"+code,f'The {en} of “{marked}” is “{form}”.',f'表示“{focus}”的这个词，其{cn}是 {form}。')
    for field,label,cn in [("bnc","British National Corpus","英国国家语料库"),("frq","Corpus of Contemporary American English","美国当代英语语料库")]:
        rank=(entry.get(field) or "").strip()
        if rank.isdigit() and int(rank)>0:
            yield make(field,f'In the {label}, “{marked}” ranks {int(rank):,} by frequency.',
                f'在{cn}中，表示“{focus}”的这个词按使用频率排在第{int(rank)}位。')
    letters=[c for c in term.lower() if c.isascii() and c.isalpha()]
    if not letters: return
    double=re.search(r"([a-z])\1",term.lower())
    if double:
        yield make("double",f'The spelling of “{marked}” includes a double {double[1]}.',f'表示“{focus}”的这个词在拼写时要连写两个字母 {double[1].upper()}。')
    yield make("ends",f'The word “{marked}” begins with {letters[0].upper()} and ends with {letters[-1].upper()}.',
        f'表示“{focus}”的这个词，其首字母是 {letters[0].upper()}，末字母是 {letters[-1].upper()}。')
    yield make("length",f'There are {len(letters)} letters in “{marked}”.',f'表示“{focus}”的这个词由 {len(letters)} 个字母拼成。')
