# Person segmentation model

`core/src/main/resources/editforge/selfie.seg` is MediaPipe's selfie segmentation network
(Apache 2.0, see `NOTICE-selfie.txt` next to it), repacked for EditForge's pure-Kotlin interpreter
(`core/…/person/Segmenter.kt`), so both apps find people the same way without a native ML runtime.

- `tfl.py` reads a `.tflite` file into a plain op list (`pip install tflite flatbuffers numpy pillow`).
- `convert.py model.tflite out.seg` writes the packed model (fp16 weights, DEQUANTIZE folded away).
- `ref.py model.tflite image.png mask.png` runs the network in numpy; `core/src/test/resources/person`
  holds its mask for a test photo (NASA portrait, public domain), which `PersonTest` checks the
  Kotlin interpreter against.

The model came from the `mediapipe` 0.10.18 wheel on PyPI
(`mediapipe/modules/selfie_segmentation/selfie_segmentation.tflite`): input 256×256 RGB in 0–1,
output a 256×256 person probability.
