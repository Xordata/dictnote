# -*- coding: utf-8 -*-
r"""DictNote translation sidecar: CTranslate2, протокол JSON-lines через stdin/stdout.

Запуск:  python transl_server.py --models U:\AISess\transl\models
Запрос:  {"id":1,"engine":"opus","src":"ru","tgt":"en","text":"..."}
Ответ:   {"id":1,"ok":true,"text":"..."} | {"id":1,"ok":false,"err":"..."}
При старте: {"ready":true,"engines":{"opus":true,"nllb":true}}

Движки:
  opus — OPUS-MT Marian int8, только ru<->en (папки models/ru-en, models/en-ru)
  nllb — NLLB-200-distilled-600M int8, 200 языков (models/nllb), коды FLORES
"""
import argparse, io, json, os, sys, threading

sys.stdin = io.TextIOWrapper(sys.stdin.buffer, encoding="utf-8", errors="replace")
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace", newline="\n")
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding="utf-8", errors="replace")

ap = argparse.ArgumentParser()
ap.add_argument("--models", required=True)
A = ap.parse_args()
M = A.models

lock = threading.Lock()          # CT2 Translator не для конкурентных вызовов
_tr = {}                         # кэш загруженных движков
_sp = {}

def out(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
    sys.stdout.flush()

def sp_load(path):
    if path not in _sp:
        import sentencepiece as spm
        p = spm.SentencePieceProcessor()
        p.load(path)
        _sp[path] = p
    return _sp[path]

def get_opus(direction):
    key = "opus:" + direction
    if key not in _tr:
        import ctranslate2
        d = os.path.join(M, direction)
        _tr[key] = (ctranslate2.Translator(d, device="cpu", inter_threads=4),
                    sp_load(os.path.join(d, "source.spm")),
                    sp_load(os.path.join(d, "target.spm")))
    return _tr[key]

def get_nllb():
    key = "nllb"
    if key not in _tr:
        import ctranslate2
        d = os.path.join(M, "nllb")
        _tr[key] = (ctranslate2.Translator(d, device="cpu", inter_threads=4),
                    sp_load(os.path.join(d, "sentencepiece.bpe.model")))
    return _tr[key]

def split_lines(text):
    parts = [p for p in text.split("\n")]
    return parts if parts else [""]

def do_opus(src, tgt, text):
    if {src, tgt} != {"ru", "en"}:
        raise ValueError("opus умеет только ru<->en")
    tr, sps, spt = get_opus("ru-en" if src == "ru" else "en-ru")
    res = []
    for line in split_lines(text):
        if not line.strip():
            res.append(line)
            continue
        toks = sps.encode(line, out_type=str) + ["</s>"]
        h = tr.translate_batch([toks], beam_size=4, num_hypotheses=1,
                               no_repeat_ngram_size=4)[0]
        res.append(spt.decode(h.hypotheses[0]))
    return "\n".join(res)

_nllb_vocab = None
def nllb_vocab():
    global _nllb_vocab
    if _nllb_vocab is None:
        with open(os.path.join(M, "nllb", "shared_vocabulary.json"), encoding="utf-8") as f:
            _nllb_vocab = set(json.load(f))
    return _nllb_vocab

def do_nllb(src, tgt, text):
    # защита от кодов не того пространства ("ru"/"en" вместо кодов модели): модель от мусора зацикливается
    v = nllb_vocab()
    for code in (src, tgt):
        if not (len(code) == 8 and code[3] == "_" and code[:3].isalpha() and code[:3].islower()
                and code[4:].isalpha() and code in v):
            raise ValueError("NLLB: неизвестный код языка «%s» (формат типа rus_Cyrl)" % code)
    tr, sps = get_nllb()
    res = []
    for line in split_lines(text):
        if not line.strip():
            res.append(line)
            continue
        toks = [src] + sps.encode(line, out_type=str) + ["</s>"]
        h = tr.translate_batch([toks], beam_size=4, num_hypotheses=1,
                               target_prefix=[[tgt]], no_repeat_ngram_size=4)[0]
        pieces = h.hypotheses[0]
        if pieces and pieces[0] == tgt:
            pieces = pieces[1:]
        res.append(sps.decode(pieces))
    return "\n".join(res)

def engines_avail():
    d = os.path.join(M, "ru-en")
    opus = os.path.exists(os.path.join(d, "model.bin")) and \
           os.path.exists(os.path.join(M, "en-ru", "model.bin"))
    nllb = os.path.exists(os.path.join(M, "nllb", "model.bin"))
    return {"opus": opus, "nllb": nllb}

def main():
    out({"ready": True, "engines": engines_avail()})
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except ValueError as e:
            out({"id": None, "ok": False, "err": "bad json: %s" % e})
            continue
        rid = req.get("id")
        try:
            eng = req.get("engine", "opus")
            if eng == "opus":
                text = do_opus(req["src"], req["tgt"], req["text"])
            elif eng == "nllb":
                text = do_nllb(req["src"], req["tgt"], req["text"])
            else:
                raise ValueError("неизвестный движок: " + eng)
            out({"id": rid, "ok": True, "text": text})
        except Exception as e:
            out({"id": rid, "ok": False, "err": str(e)})

if __name__ == "__main__":
    main()
