"""Chuyển các mô hình wav2vec2-CTC trong tools/models.json sang ONNX (int8) để app chạy offline."""
import json
import traceback
from pathlib import Path

import numpy as np
import torch
from transformers import Wav2Vec2CTCTokenizer, Wav2Vec2ForCTC

OUT = Path("out")
OUT.mkdir(exist_ok=True)
models = json.load(open("tools/models.json", encoding="utf-8"))


class Wrap(torch.nn.Module):
    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, x):
        return self.m(x).logits


def try_run(path):
    import onnxruntime as ort
    s = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
    x = np.random.randn(1, 16000 * 3).astype(np.float32)
    return s.run(None, {"input": x})[0]


done = []
for m in models:
    slug, hf = m["slug"], m["hf"]
    try:
        print("==>", hf, flush=True)
        tok = Wav2Vec2CTCTokenizer.from_pretrained(hf)
        meta = {"vocab": tok.get_vocab(), "blank": tok.pad_token_id, "delim": tok.word_delimiter_token}
        (OUT / f"{slug}.vocab.json").write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")

        model = Wav2Vec2ForCTC.from_pretrained(hf, attn_implementation="eager").eval()
        fp32 = OUT / f"{slug}.fp32.onnx"
        with torch.no_grad():
            torch.onnx.export(
                Wrap(model), torch.randn(1, 16000 * 4), str(fp32),
                input_names=["input"], output_names=["logits"],
                dynamic_axes={"input": {1: "n"}, "logits": {1: "t"}},
                opset_version=17, do_constant_folding=True,
            )
        final = OUT / f"{slug}.onnx"
        try:
            from onnxruntime.quantization import QuantType, quantize_dynamic
            quantize_dynamic(str(fp32), str(final), weight_type=QuantType.QInt8,
                             op_types_to_quantize=["MatMul"])
            out = try_run(final)
            print("   int8 OK", out.shape, flush=True)
            fp32.unlink()
        except Exception:
            traceback.print_exc()
            print("   int8 lỗi -> dùng bản fp32", flush=True)
            if final.exists():
                final.unlink()
            fp32.rename(final)
        done.append({
            "id": slug, "name": m["name"], "note": m.get("note", ""),
            "onnx": final.name, "vocab": f"{slug}.vocab.json",
            "sizeMB": round(final.stat().st_size / 1e6),
        })
    except Exception:
        traceback.print_exc()
        print("   BỎ QUA mô hình này:", hf, flush=True)

if not done:
    raise SystemExit("Không chuyển được mô hình nào")
(OUT / "models.json").write_text(json.dumps(done, ensure_ascii=False, indent=1), encoding="utf-8")
print("Xong:", [d["id"] for d in done])
