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

`train.py SHARDS RUN2 --init RUN/last.pt` goes on from an earlier run, with new
photos for example, and `export.py RUN/last.pt RUN2/last.pt pagenet.onnx` writes
the average of the weights of both.

`python gen.py DATA 1` draws a sheet of examples to `sheet.jpg`.

`python evaluate.py pagenet.onnx PHOTOS` compares the network with the classic
edge search on real photos with known corners (see the top of the script).

## The model in the app

`androidApp/src/main/assets/models/pagenet.onnx` (about 2 MB, 538,000 weights)
was made with the steps above. A test compares it with this table, so that the
two change together.

| | |
| --- | --- |
| SHA-256 | `80c895881d1c9a48e1119b7d595b67c1944f1e5470aa8e142fe5536478caca20` |
| Photos | 105,500 generated ones, 2,000 of them for checking only |
| Steps | 44,500 in four runs, each starting from the one before |
| Weights | the average of those after the second run (24,500 steps) and after the fourth |

Between the runs the generator learned to draw what the model before it got
wrong: dark and polished tables, large pictures, hands of natural size, cables
and pens over the edge, washed-out paper, crumpled sheets, and pages that fill
the photo as in an ordinary scan (`data.py --close`). Without those last ones,
the third run found more flat pages but was less exact on bent sheets. The
average with the second run finds nearly as many pages as the fourth alone, and
fewer photos come out worse than before. Tables that end close to the page
(`draw_rim` in `gen.py`) came later; this model has not seen them.

Results on photos that were never used for training, found with an overlap of
more than one half:

| Real photos | Classic search | This model |
| --- | --- | --- |
| SmartDoc 2015, 300 frames of video on five desks | 24% | 99% |
| UVDoc benchmark, 50 bent and folded sheets | 64% | 98% |
