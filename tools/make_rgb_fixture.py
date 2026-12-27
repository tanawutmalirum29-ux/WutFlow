"""Build a test-only signed INT8 mean-RGB graph. Needs flatbuffers and tflite for Python."""
from pathlib import Path
import struct
import flatbuffers
import tflite as t

b = flatbuffers.Builder(1024)


def vector(start, values, put):
    start(b, len(values))
    for x in reversed(values):
        put(x)
    return b.EndVector()


def offsets(start, values):
    return vector(start, values, b.PrependUOffsetTRelative)


def tensor(name, dims, buffer=0):
    label = b.CreateString(name)
    shape = vector(t.TensorStartShapeVector, dims, b.PrependInt32)
    if not buffer:
        scale = vector(t.QuantizationParametersStartScaleVector, [1/256], b.PrependFloat32)
        zero = vector(t.QuantizationParametersStartZeroPointVector, [-128], b.PrependInt64)
        t.QuantizationParametersStart(b)
        t.QuantizationParametersAddScale(b, scale)
        t.QuantizationParametersAddZeroPoint(b, zero)
        quant = t.QuantizationParametersEnd(b)
    t.TensorStart(b)
    t.TensorAddName(b, label)
    t.TensorAddType(b, t.TensorType.INT32 if buffer else t.TensorType.INT8)
    t.TensorAddShape(b, shape)
    t.TensorAddBuffer(b, buffer)
    if not buffer:
        t.TensorAddQuantization(b, quant)
    return t.TensorEnd(b)


t.BufferStart(b)
blank = t.BufferEnd(b)
dims = b.CreateByteVector(struct.pack("<ii", 1, 2))
t.BufferStart(b)
t.BufferAddData(b, dims)
buffers = offsets(t.ModelStartBuffersVector, [blank, t.BufferEnd(b)])
t.OperatorCodeStart(b)
t.OperatorCodeAddBuiltinCode(b, t.BuiltinOperator.MEAN)
t.OperatorCodeAddDeprecatedBuiltinCode(b, t.BuiltinOperator.MEAN)
t.OperatorCodeAddVersion(b, 2)
codes = offsets(t.ModelStartOperatorCodesVector, [t.OperatorCodeEnd(b)])
tensors = offsets(t.SubGraphStartTensorsVector, [
    tensor("image", [1, 32, 32, 3]), tensor("axes", [2], 1), tensor("rgb", [1, 3])])
t.ReducerOptionsStart(b)
opts = t.ReducerOptionsEnd(b)
args = vector(t.OperatorStartInputsVector, [0, 1], b.PrependInt32)
result = vector(t.OperatorStartOutputsVector, [2], b.PrependInt32)
t.OperatorStart(b)
t.OperatorAddInputs(b, args)
t.OperatorAddOutputs(b, result)
t.OperatorAddBuiltinOptionsType(b, t.BuiltinOptions.ReducerOptions)
t.OperatorAddBuiltinOptions(b, opts)
ops = offsets(t.SubGraphStartOperatorsVector, [t.OperatorEnd(b)])
x = vector(t.SubGraphStartInputsVector, [0], b.PrependInt32)
y = vector(t.SubGraphStartOutputsVector, [2], b.PrependInt32)
t.SubGraphStart(b)
t.SubGraphAddTensors(b, tensors)
t.SubGraphAddOperators(b, ops)
t.SubGraphAddInputs(b, x)
t.SubGraphAddOutputs(b, y)
graphs = offsets(t.ModelStartSubgraphsVector, [t.SubGraphEnd(b)])
t.ModelStart(b)
t.ModelAddVersion(b, 3)
t.ModelAddOperatorCodes(b, codes)
t.ModelAddSubgraphs(b, graphs)
t.ModelAddBuffers(b, buffers)
b.Finish(t.ModelEnd(b), file_identifier=b"TFL3")
target = Path(__file__).resolve().parents[1] / "app/src/androidTest/assets/mean_rgb.tflite"
target.parent.mkdir(parents=True, exist_ok=True)
target.write_bytes(b.Output())
