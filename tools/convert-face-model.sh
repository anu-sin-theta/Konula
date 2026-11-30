#!/usr/bin/env bash
# Reproduces models-v1/w600k-mbf-512.tflite: InsightFace's w600k_mbf (buffalo_s recognition) ONNX -> TFLite.
# Needs Python 3.12 with: tensorflow tf-keras onnx onnx2tf onnxruntime onnx_graphsurgeon sng4onnx onnxsim ai-edge-litert
set -euo pipefail
curl -L -o w600k_mbf.onnx https://huggingface.co/immich-app/buffalo_s/resolve/main/recognition/model.onnx
onnx2tf -i w600k_mbf.onnx -o saved_model -b 1 -ois input.1:1,3,112,112 -osd -cotof   # -cotof checks the TFLite output against ONNX
cp saved_model/w600k_mbf_float32.tflite w600k-mbf-512.tflite
shasum -a 256 w600k-mbf-512.tflite   # expect ca17b05ac6e92ff819d81191d865e3864f4e6779df60468f0db547c982091033
