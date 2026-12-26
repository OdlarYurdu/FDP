# Models of the scanner

The scanner has six small networks. They are kept here in `models`, in the usual format of ONNX. The phone gets them as `app/src/main/assets/scan/*.bin`, which `engine/pack.py` makes of them (only `letters.txt` lies there as it is), and runs them with a small build of [ONNX Runtime](https://onnxruntime.ai/): see [engine](engine/README.md). Nothing here is needed to build the app; these files show where the models come from and how to make them again.

| File | What it does | From |
|---|---|---|
| `corners.onnx` | finds the corners of the sheet | [DocAligner](https://github.com/DocsaidLab/DocAligner), LCNet100, Apache 2.0 |
| `flatten.onnx` | tells how a page is bent | [UVDoc](https://huggingface.co/PaddlePaddle/UVDoc_onnx) by PaddlePaddle, only the part up to the grid, Apache 2.0 |
| `lines.onnx` | finds lines of text | PP-OCRv6 small, detection, [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR), Apache 2.0 |
| `letters.onnx`, `letters.txt` | reads a line | PP-OCRv6 small, recognition, PaddleOCR, Apache 2.0 |
| `print.onnx` | black letters on white paper, for "Like Word" | trained for FDP with the files in `clean`, AGPL 3.0 like FDP |
| `clean.onnx` | white paper, with the colours and half-tones of the page | the same network, trained further to keep them |

## What was changed

`shrink.py DOWNLOADS OUTPUT` keeps the weights of the first four as 8-bit numbers, with a scale for every channel, and takes the signs out of `letters` that FDP does not read (1227 stay: Latin with ə, ğ, ı and ş, Greek, mathematics). It expects:

| Name | SHA-256 |
|---|---|
| `corners.onnx` | `f4117b786e3a18470f3865c93f3c2bd69d9b998edd60f385574a5c665e79594e` |
| `uvdoc.onnx` | `a3b1cbf9ca5216c39cd53cb63af8fbe91414e74d0f0adb1a6f1ba38f56979ae6` |
| `det-6small.onnx` | `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e` |
| `rec-6small.onnx` with its settings `rec-6small.yml` | `5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634` |

## Training `clean` and `print`

Pages and their "photos" are drawn by `clean/data.py`: random words with Azerbaijani letters, tables, drawings and handwriting, then folds, shadows, haze, blur, noise and JPEG. No pictures of other people are used. It needs PyTorch, OpenCV, Pillow, onnx and fonts that have Azerbaijani letters (`fc-list :lang=az`).

```bash
cd scan/clean && T=2 W=2 LR=1.8e-3 python train.py 240 && python export.py n-14000.pt ../models/print.onnx
```

`print.onnx` is the state after 14000 of 21109 steps (four hours on four processor cores). Compared in black and white:

| | an early state | `print` | after 8000 steps | after 21109 steps |
|---|---|---|---|---|
| 21 photos of real pages: half-tones left, share of the page | 8.6 % | 4.8 % | 3.7 % | 5.1 % |
| 360 drawn pages not used in the training: ink that got lost | 12.0 % | 7.6 % | 8.7 % | 7.3 % |
| the same pages: paper that got dirty | 0.89 % | 0.74 % | 0.91 % | 0.78 % |

The state after 8000 steps leaves fewer half-tones on a leaflet with a coloured ground, but loses more ink and keeps white blotches on a dark page. Longer training is better on drawn pages and not on real ones.

### Colours and half-tones

`print` makes coloured boxes much darker and takes the half-tones out of photographs. `clean.onnx` is for the filters that keep them. It starts from the state that became `print.onnx` (as `start.pt`) and learns, with `TONES=1`, that everything printed stays as bright as it is, on pages with many more pictures:

```bash
cd scan/clean && TONES=1 T=2 W=2 LR=1.5e-3 python train.py 300 && python export.py n-16000.pt ../models/clean.onnx
```

Alone it takes some shadows for grey print. `print` knows paper better, so the app asks both (`Cleaner.joined`): a light grey without colour becomes white where `print` sees paper. `before` is the model of FDP 1.9, an early state of the training of `print`:

| | before | `clean` alone | both, as in the app |
|---|---|---|---|
| 240 drawn pages not used in the training: black ink, mean error | 17.4 % | 9.4 % | 9.5 % |
| the same pages: colours and half-tones | 19.9 % | 14.5 % | 16.3 % |
| the same pages: white paper | 0.91 % | 0.73 % | 0.54 % |
| 21 photos of real pages: plain paper left grey, share of the page | 0.48 % | 3.97 % | 0.70 % |

`clean.onnx` is the state after 16000 of 23702 steps. The last one is no better: 16.0 % instead of 16.3 % for colours and half-tones, and 0.72 % instead of 0.70 % on real paper.

What is left grey on real paper are mostly printed grey bands and the edges of sheets. Numbers do not tell everything: look at real photos in all filters before replacing one of the files. What to do then for the phone is said in [engine](engine/README.md#when-a-model-changes).
