"""Export safe numerical arrays and Keras reference outputs, or validate Torch conversion.

Run --keras in the isolated TensorFlow environment, then --torch in a Torch environment.
Only convolutional weights are read from HDF5; no serialized Python/Lambda is loaded.
"""
import argparse
import hashlib
import json
from pathlib import Path
import numpy as np


def main(args):
    root = Path(args.root)
    if args.keras:
        import h5py
        import tensorflow as tf
        from PIL import Image
        from skimage.transform import resize
        tf.config.threading.set_intra_op_parallelism_threads(4)
        tf.config.threading.set_inter_op_parallelism_threads(2)
        base = tf.keras.applications.VGG16(weights=None, include_top=False, input_shape=(224,224,3))
        conv = tf.keras.layers.Conv2D(512, 3, activation='relu', name='conv2d_1')
        output = tf.keras.layers.GlobalAveragePooling2D()(conv(base.output))
        model = tf.keras.Model(base.input, output)
        arrays = {}
        with h5py.File(root/'pretrained.h5') as f:
            for layer in model.layers:
                if isinstance(layer, tf.keras.layers.Conv2D):
                    w = np.asarray(f[f'model_1/{layer.name}/kernel:0'])
                    b = np.asarray(f[f'model_1/{layer.name}/bias:0'])
                    layer.set_weights([w,b])
                    arrays[layer.name+'/kernel'], arrays[layer.name+'/bias'] = w,b
        np.savez(root/'converted_arrays.npz', **arrays)
        data = Path(args.data)
        rows = [json.loads(line) for line in (data/'manifest.jsonl').read_text().splitlines()]
        examples = []
        seen = set()
        for r in rows:
            if r['split'] != 'train' or r['brand_id'] in seen: continue
            seen.add(r['brand_id'])
            with Image.open(data/r['file']) as im:
                im = im.convert('RGB'); side = min(im.size)
                examples.append(resize(np.asarray(im.crop((0,0,side,side))), (224,224), anti_aliasing=True).astype('float32'))
        x = np.stack(examples)
        y = model(x, training=False).numpy()
        np.savez(root/'conversion_fixtures.npz', input=x, output=y)
        print('Keras reference outputs:', y.shape, 'range', float(y.min()), float(y.max()))
    else:
        import torch
        from visualphishnet_model import keras_state
        torch.set_num_threads(4)
        with np.load(root/'converted_arrays.npz') as arrays:
            model = keras_state(arrays).eval()
        with np.load(root/'conversion_fixtures.npz') as data:
            with torch.no_grad(): y = model(torch.from_numpy(data['input'].transpose(0,3,1,2))).numpy()
            target = data['output']
            np.testing.assert_allclose(y, target, rtol=2e-4, atol=2e-5)
            cosine = np.sum(y*target,1)/(np.linalg.norm(y,axis=1)*np.linalg.norm(target,axis=1))
        torch.save({'state_dict': model.state_dict(), 'architecture':'VGG16 + Conv3x3 valid 512 ReLU + global average pooling',
                    'checkpoint_sha256':hashlib.sha256((root/'pretrained.h5').read_bytes()).hexdigest()},root/'visualphishnet.pt')
        report = {'passed':True,'samples':len(y),'max_absolute_error':float(np.max(np.abs(y-target))),
                  'min_cosine':float(cosine.min()),'rtol':2e-4,'atol':2e-5,'torch':torch.__version__,
                  'reference':'TensorFlow 2.15.1 reconstructed PhishingBaseline encoder; all 14 convs loaded from HDF5',
                  'fixture_split':'train only; one example per label'}
        (root/'conversion_check.json').write_text(json.dumps(report,indent=2)+'\n')
        print(json.dumps(report,indent=2))


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--root',required=True); p.add_argument('--data')
    p.add_argument('--keras',action='store_true')
    main(p.parse_args())
