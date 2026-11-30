"""PhishingBaseline's released VisualPhishNet encoder (3x3 conv, average pool).

This release is distinct from the original author's 5x5/max-pool notebook.
Weights are converted from Keras HWIO kernels; no ImageNet fallback is used.
"""
import torch
from torch import nn
from torchvision.models.vgg import make_layers, cfgs


class VisualPhishNet(nn.Module):
    def __init__(self):
        super().__init__()
        self.features = make_layers(cfgs['D'])
        self.extra = nn.Conv2d(512, 512, 3)

    def forward(self, x):
        return torch.relu(self.extra(self.features(x))).mean(dim=(2, 3))


CONV_NAMES = [f'block{b}_conv{c}' for b, count in enumerate([2, 2, 3, 3, 3], 1)
              for c in range(1, count + 1)]


def keras_state(arrays):
    model = VisualPhishNet()
    state = {}
    layers = [(f'features.{i}', layer) for i, layer in enumerate(model.features)
              if isinstance(layer, nn.Conv2d)] + [('extra', model.extra)]
    for name, (prefix, layer) in zip(CONV_NAMES + ['conv2d_1'], layers):
        state[prefix + '.weight'] = torch.from_numpy(arrays[name + '/kernel'].transpose(3, 2, 0, 1).copy())
        state[prefix + '.bias'] = torch.from_numpy(arrays[name + '/bias'].copy())
        assert state[prefix + '.weight'].shape == layer.weight.shape
    model.load_state_dict(state, strict=True)
    return model
