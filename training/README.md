# Training the page finder

AquaScan finds the page in a photo with a small neural network that runs on the
phone. Everything needed to build that network from nothing is in this folder.
It starts from random weights and learns only from generated photos, so the
result has no strings attached: the weights are GPL-3.0-or-later like the app.

## Images used

`DATA` is a folder with three subfolders. None of these images are in the
repository, and none show people or private documents.

| Folder | What | Licence |
| --- | --- | --- |
| `textures/` | photos of wood, cloth, stone, floors | CC0 (Poly Haven, ambientCG) |
| `scenes/` | crops of indoor panoramas | CC0 (Poly Haven) |
| `sheets/` | brightness and shape of blank folded sheets, one `.npz` each | MIT (UVDoc) |

The generator also works without them, using drawn backgrounds only.

## Steps

```
g++ -O3 -march=native -shared -fPIC raster.cpp -o libraster.so
pip install torch numpy opencv-python-headless pillow onnx onnxruntime
python data.py SHARDS --count 60000 --textures DATA   # generate photos with exact outlines
python train.py SHARDS RUN --hours 4                  # train on the processor
python export.py RUN/last.pt pagenet.onnx             # write the model file
```

`python gen.py DATA 1` draws a sheet of examples to `sheet.jpg`.
