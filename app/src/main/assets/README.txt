SPEECH SEPARATOR - Model Placement
====================================

Place your exported ONNX model file here:

  speech_separator.onnx

How to generate the model:
1. Open Google Colab
2. Run the export_model_to_onnx.py script from the project root
3. Download the generated speech_separator.onnx file
4. Copy it to this directory (app/src/main/assets/)

Without the model, the app runs in "Demo Mode" using signal processing.
With the model, it uses real AI-powered speech separation.
