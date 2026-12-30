// Marian (OPUS-MT) движок на candle: pack = config.json + model.safetensors(f16)
// + source.spm + target.spm + vocab.json. Жадное декодирование, лимит 256 токенов.
use crate::marian::{Config, MTModel};
use crate::spm;
use anyhow::{Context, Result};
use candle::{DType, Device, Tensor};
use candle_nn::VarBuilder;
use std::path::Path;
use tokenizers::Tokenizer;

pub struct Transl {
    cfg: Config,
    model: MTModel,
    tok_src: Tokenizer,
    tok_tgt: Tokenizer,
    device: Device,
}

fn act(s: &str) -> candle_nn::Activation {
    match s {
        "relu" => candle_nn::Activation::Relu,
        "gelu" => candle_nn::Activation::Gelu,
        "gelu_new" => candle_nn::Activation::NewGelu,
        _ => candle_nn::Activation::Silu,
    }
}

pub fn load(dir: &str) -> Result<Transl> {
    let d = Path::new(dir);
    let cj: serde_json::Value =
        serde_json::from_slice(&std::fs::read(d.join("config.json")).context("config.json")?)
            .context("config.json parse")?;
    let g = |k: &str| -> Result<usize> {
        cj[k].as_u64().with_context(|| format!("config: {k}")).map(|v| v as usize)
    };
    let cfg = Config {
        vocab_size: g("vocab_size")?,
        decoder_vocab_size: Some(g("decoder_vocab_size")?),
        max_position_embeddings: g("max_position_embeddings")?,
        encoder_layers: g("encoder_layers")?,
        encoder_ffn_dim: g("encoder_ffn_dim")?,
        encoder_attention_heads: g("encoder_attention_heads")?,
        decoder_layers: g("decoder_layers")?,
        decoder_ffn_dim: g("decoder_ffn_dim")?,
        decoder_attention_heads: g("decoder_attention_heads")?,
        use_cache: true,
        is_encoder_decoder: true,
        activation_function: act(cj["activation_function"].as_str().unwrap_or("swish")),
        d_model: g("d_model")?,
        decoder_start_token_id: g("decoder_start_token_id")? as u32,
        scale_embedding: cj["scale_embedding"].as_bool().unwrap_or(true),
        pad_token_id: g("pad_token_id")? as u32,
        eos_token_id: g("eos_token_id")? as u32,
        forced_eos_token_id: g("forced_eos_token_id")? as u32,
        share_encoder_decoder_embeddings: cj["share_encoder_decoder_embeddings"]
            .as_bool()
            .unwrap_or(true),
    };
    let device = Device::Cpu;
    // Файлы на диске — f16 (экономия трафика/места), в RAM грузим f32:
    // на жадном декодировании f16-логиты теряют близкие решения (обрыв фраз,
    // подмена глаголов), f32 даёт качество как на десктопе. Цена ~1 с/фраза.
    let vb = unsafe {
        VarBuilder::from_mmaped_safetensors(&[d.join("model.safetensors")], DType::F32, &device)
            .context("model.safetensors")?
    };
    let model = MTModel::new(&cfg, vb).context("MTModel::new")?;
    let tok_src = spm::tokenizer(d.join("source.spm"), d.join("vocab.json")).context("tok src")?;
    let tok_tgt = spm::tokenizer(d.join("target.spm"), d.join("vocab.json")).context("tok tgt")?;
    Ok(Transl { cfg, model, tok_src, tok_tgt, device })
}

const MAX_ENC: usize = 480;
const MAX_DEC: usize = 160;
const NO_REPEAT_NGRAM: usize = 4;
// Сколько подряд токенов без букв терпим: поток «( ( :) ::» — мусорная ветка
// декодирования, тянуть её до MAX_DEC = десятки секунд и мусор на экране.
const MAX_NONLETTER_RUN: usize = 10;

// Токены, которые завершат n-gram, уже встречавшийся в ids (страховка жадного
// декодирования от петель «and the '80s, and the '80s...»). Сравнение — по
// нижнему регистру кусков spm, иначе «In the Roman Empire» ≠ «in the Roman
// Empire» (разные id из-за регистра) и петля проскакивает.
fn banned_next(ids: &[u32], pieces: &[String], n: usize) -> Vec<u32> {
    if pieces.len() < n {
        return Vec::new();
    }
    let prefix = &pieces[pieces.len() - (n - 1)..];
    let mut out = Vec::new();
    for i in 0..=pieces.len() - n {
        if &pieces[i..i + n - 1] == prefix {
            out.push(ids[i + n - 1]);
        }
    }
    out
}

// Разбивка на предложения: длинные абзацы OPUS переваривает хуже, а по
// предложениям и качество выше, и живой режим отдаёт текст частями.
fn split_sentences(text: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut cur = String::new();
    let mut it = text.chars().peekable();
    while let Some(c) = it.next() {
        cur.push(c);
        if (c == '.' || c == '!' || c == '?') && matches!(it.peek(), Some(ch) if ch.is_whitespace()) {
            out.push(std::mem::take(&mut cur));
        }
    }
    if !cur.trim().is_empty() {
        out.push(cur);
    }
    out
}

impl Transl {
    pub fn translate(&mut self, text: &str) -> Result<String> {
        let mut out = Vec::new();
        for line in text.split('\n') {
            if line.trim().is_empty() {
                out.push(String::new());
                continue;
            }
            let sents = split_sentences(line.trim());
            let mut parts = Vec::with_capacity(sents.len());
            for s in sents {
                let s = s.trim();
                if s.is_empty() {
                    continue;
                }
                parts.push(self.translate_line(s)?);
            }
            out.push(parts.join(" "));
        }
        Ok(out.join("\n"))
    }

    fn translate_line(&mut self, text: &str) -> Result<String> {
        let mut tokens: Vec<u32> = self
            .tok_src
            .encode(text, true)
            .map_err(|e| anyhow::anyhow!("encode: {e}"))?
            .get_ids()
            .to_vec();
        tokens.push(self.cfg.eos_token_id);
        if tokens.len() > MAX_ENC {
            tokens.truncate(MAX_ENC);
        }
        let t = Tensor::new(tokens.as_slice(), &self.device)?.unsqueeze(0)?;
        let enc = self.model.encoder().forward(&t, 0)?;
        // KV-кэш декодера живёт в модели — обязателен сброс между переводами,
        // иначе вторая фраза attends на первую и модель сыпет мусором.
        self.model.decoder().reset_kv_cache();
        let mut ids: Vec<u32> = vec![self.cfg.decoder_start_token_id];
        let mut pieces: Vec<String> = vec![self
            .tok_tgt
            .id_to_token(self.cfg.decoder_start_token_id)
            .unwrap_or_default()
            .to_lowercase()];
        let mut nonletter = 0usize;
        for index in 0..MAX_DEC {
            let ctx = if index >= 1 { 1 } else { ids.len() };
            let start = ids.len() - ctx;
            let inp = Tensor::new(&ids[start..], &self.device)?.unsqueeze(0)?;
            let logits = self.model.decode(&inp, &enc, start)?;
            let logits = logits.squeeze(0)?;
            let logits = logits.get(logits.dim(0)? - 1)?;
            // Жадный выбор с запретом повторяющихся 4-грамм.
            let v = logits.to_vec1::<f32>()?;
            let ban = banned_next(&ids, &pieces, NO_REPEAT_NGRAM);
            let mut token = 0u32;
            let mut best = f32::NEG_INFINITY;
            for (i, &x) in v.iter().enumerate() {
                if x > best && !ban.contains(&(i as u32)) {
                    best = x;
                    token = i as u32;
                }
            }
            ids.push(token);
            let piece = self.tok_tgt.id_to_token(token).unwrap_or_default();
            pieces.push(piece.to_lowercase());
            if token == self.cfg.eos_token_id || token == self.cfg.forced_eos_token_id {
                break;
            }
            // анти-мусор: серия токенов без букв = модель сорвалась в петли
            if piece.chars().any(|c| c.is_alphabetic()) {
                nonletter = 0;
            } else {
                nonletter += 1;
                if nonletter > MAX_NONLETTER_RUN {
                    break;
                }
            }
        }
        let out_ids: Vec<u32> = ids[1..]
            .iter()
            .copied()
            .filter(|&t| t != self.cfg.eos_token_id && t != self.cfg.forced_eos_token_id)
            .collect();
        self.tok_tgt
            .decode(&out_ids, true)
            .map_err(|e| anyhow::anyhow!("decode: {e}"))
    }
}
