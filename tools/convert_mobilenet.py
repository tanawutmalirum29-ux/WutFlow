"""TensorFlow CPU 2.17.1. Convert the published ImageNet checkpoint, without a classifier."""
import argparse
import hashlib
from pathlib import Path
import tensorflow as tf
from tensorflow.python.framework.convert_to_constants import convert_variables_to_constants_v2

URL = ("https://storage.googleapis.com/tensorflow/keras-applications/mobilenet_v3/"
       "weights_mobilenet_v3_small_224_1.0_float_no_top_v2.h5")
SHA = "002803a73df2ab65425267ee2082d1ec213b6aa9716f19ac1a1ed5361239c5f6"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--weights", type=Path)
    args = parser.parse_args()
    weights = args.weights or Path(tf.keras.utils.get_file(origin=URL, file_hash=SHA))
    if hashlib.sha256(weights.read_bytes()).hexdigest() != SHA:
        raise ValueError("Wrong checkpoint")
    model = tf.keras.applications.MobileNetV3Small(
        input_shape=(224, 224, 3), include_top=False, pooling="avg",
        include_preprocessing=True, weights=str(weights))
    function = tf.function(lambda x: model(x, training=False))
    frozen = convert_variables_to_constants_v2(function.get_concrete_function(
        tf.TensorSpec([1, 224, 224, 3], tf.float32, name="rgb")))
    converter = tf.lite.TFLiteConverter.from_concrete_functions([frozen])
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    converter.target_spec.supported_types = [tf.float16]
    data = converter.convert()
    args.output.write_bytes(data)
    print(len(data), hashlib.sha256(data).hexdigest())


if __name__ == "__main__":
    main()
