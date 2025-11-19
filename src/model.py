"""
Segmentation model with DINOv3 backbone and decoder head.
Supports both DPT-style decoder and linear decoder.
"""

import torch
import torch.nn as nn
import torch.nn.functional as F
from typing import List, Optional


class DPTHead(nn.Module):
    """Dense Prediction Transformer (DPT) head for segmentation."""
    
    def __init__(
        self,
        nclass: int,
        in_channels: List[int],
        features: int = 256,
        use_bn: bool = False,
        out_channels: List[int] = [256, 512, 1024, 2048],
    ):
        super(DPTHead, self).__init__()
        self.projects = nn.ModuleList([
            nn.Conv2d(
                in_channels=in_ch,
                out_channels=out_ch,
                kernel_size=1,
                stride=1,
                padding=0,
            ) for in_ch, out_ch in zip(in_channels, out_channels)
        ])
        
        self.scratch = self._make_scratch(
            out_channels,
            features,
            groups=1,
            expand=False,
        )
        self.scratch.stem_transpose = None
        self.scratch.output_conv = nn.Conv2d(
            features * len(out_channels),
            nclass,
            kernel_size=1,
            stride=1,
            padding=0
        )
    
    def _make_scratch(self, in_shape, out_shape, groups=1, expand=False):
        """Create scratch layers for feature fusion."""
        scratch = nn.Module()
        scratch.layer1_rn = nn.Conv2d(
            in_shape[0], out_shape, kernel_size=3, stride=1,
            padding=1, bias=False, groups=groups
        )
        scratch.layer2_rn = nn.Conv2d(
            in_shape[1], out_shape, kernel_size=3, stride=1,
            padding=1, bias=False, groups=groups
        )
        scratch.layer3_rn = nn.Conv2d(
            in_shape[2], out_shape, kernel_size=3, stride=1,
            padding=1, bias=False, groups=groups
        )
        scratch.layer4_rn = nn.Conv2d(
            in_shape[3], out_shape, kernel_size=3, stride=1,
            padding=1, bias=False, groups=groups
        )
        return scratch
    
    def forward(self, out_features: List[torch.Tensor], patch_h: int, patch_w: int):
        """Forward pass through DPT head."""
        out = []
        for i, x in enumerate(out_features):
            # Reshape from (B, N, C) to (B, C, H, W)
            x = x.permute(0, 2, 1).reshape((x.shape[0], x.shape[-1], patch_h, patch_w))
            x = self.projects[i](x)
            out.append(x)
        
        # Process through scratch layers
        layer_1_rn = self.scratch.layer1_rn(out[0])
        layer_2_rn = self.scratch.layer2_rn(out[1])
        layer_3_rn = self.scratch.layer3_rn(out[2])
        layer_4_rn = self.scratch.layer4_rn(out[3])
        
        # Upsample to same size
        target_hw = layer_1_rn.shape[-2:]
        layer_2_up = F.interpolate(
            layer_2_rn, size=target_hw, mode="bilinear", align_corners=True
        )
        layer_3_up = F.interpolate(
            layer_3_rn, size=target_hw, mode="bilinear", align_corners=True
        )
        layer_4_up = F.interpolate(
            layer_4_rn, size=target_hw, mode="bilinear", align_corners=True
        )
        
        # Concatenate and output
        fused = torch.cat([layer_1_rn, layer_2_up, layer_3_up, layer_4_up], dim=1)
        out = self.scratch.output_conv(fused)
        return out


class LinearHead(nn.Module):
    """Simple linear decoder head."""
    
    def __init__(
        self,
        in_channels: int,
        num_classes: int,
        use_batchnorm: bool = True,
        dropout: float = 0.1,
    ):
        super(LinearHead, self).__init__()
        self.in_channels = in_channels
        self.num_classes = num_classes
        
        layers = []
        if use_batchnorm:
            layers.append(nn.BatchNorm2d(in_channels))
        if dropout > 0:
            layers.append(nn.Dropout2d(dropout))
        layers.append(nn.Conv2d(in_channels, num_classes, kernel_size=1, padding=0))
        
        self.head = nn.Sequential(*layers)
        
        # Initialize weights
        nn.init.normal_(self.head[-1].weight, mean=0, std=0.01)
        nn.init.constant_(self.head[-1].bias, 0)
    
    def forward(self, x: torch.Tensor):
        """Forward pass."""
        return self.head(x)


class SegmentationModel(nn.Module):
    """
    Segmentation model with DINOv3 backbone.
    
    Supports:
    - DPT decoder (multi-scale features)
    - Linear decoder (single-scale features)
    """
    
    def __init__(
        self,
        backbone: nn.Module,
        num_classes: int,
        decoder_type: str = "dpt",  # "dpt" or "linear"
        intermediate_layers: Optional[List[int]] = None,
        features: int = 256,
        use_batchnorm: bool = True,
        dropout: float = 0.1,
        freeze_backbone: bool = False,
    ):
        """
        Args:
            backbone: DINOv3 backbone model
            num_classes: Number of segmentation classes
            decoder_type: Type of decoder ("dpt" or "linear")
            intermediate_layers: Layer indices to extract features from (for DPT)
            features: Feature dimension for DPT decoder
            use_batchnorm: Whether to use batch normalization
            dropout: Dropout rate
            freeze_backbone: Whether to freeze backbone weights
        """
        super(SegmentationModel, self).__init__()
        self.backbone = backbone
        self.num_classes = num_classes
        self.decoder_type = decoder_type
        self.freeze_backbone = freeze_backbone
        
        # Default intermediate layers for ViT-B/16
        if intermediate_layers is None:
            intermediate_layers = [2, 5, 8, 11]
        self.intermediate_layers = intermediate_layers
        
        # Freeze backbone if requested
        if freeze_backbone:
            self.lock_backbone()
        
        # Get backbone embedding dimension
        embed_dim = backbone.embed_dim
        
        # Create decoder
        if decoder_type == "dpt":
            # DPT decoder uses multiple layers
            in_channels = [embed_dim] * len(intermediate_layers)
            out_channels = [features * (2 ** i) for i in range(len(intermediate_layers))]
            self.decoder = DPTHead(
                nclass=num_classes,
                in_channels=in_channels,
                features=features,
                use_bn=use_batchnorm,
                out_channels=out_channels,
            )
        elif decoder_type == "linear":
            # Linear decoder uses only last layer
            self.decoder = LinearHead(
                in_channels=embed_dim,
                num_classes=num_classes,
                use_batchnorm=use_batchnorm,
                dropout=dropout,
            )
        else:
            raise ValueError(f"Unknown decoder type: {decoder_type}")
    
    def lock_backbone(self):
        """Freeze backbone parameters."""
        for param in self.backbone.parameters():
            param.requires_grad = False
    
    def forward(self, x: torch.Tensor) -> torch.Tensor:
        """
        Forward pass.
        
        Args:
            x: Input tensor of shape (B, C, H, W)
        
        Returns:
            Segmentation logits of shape (B, num_classes, H, W)
        """
        B, C, H, W = x.shape
        patch_h, patch_w = H // 16, W // 16
        
        if self.decoder_type == "dpt":
            # Extract features from intermediate layers
            features = self.backbone.get_intermediate_layers(
                x, n=self.intermediate_layers
            )
            # features is a list of (B, N, C) tensors
            logits = self.decoder(features, patch_h, patch_w)
        else:
            # Linear decoder: use last layer only
            # Get patch tokens (exclude CLS token)
            output = self.backbone.forward_features(x)
            if isinstance(output, dict):
                # Extract patch tokens
                x_patch = output["x_norm_patchtokens"]  # (B, N, C)
            else:
                # Fallback: assume output is (B, N+1, C) with CLS token
                x_patch = output[:, 1:, :]  # Remove CLS token
            
            # Reshape to (B, C, H, W)
            x_patch = x_patch.permute(0, 2, 1).reshape(B, -1, patch_h, patch_w)
            logits = self.decoder(x_patch)
        
        # Upsample to original size
        logits = F.interpolate(
            logits, size=(H, W), mode="bilinear", align_corners=False
        )
        
        return logits

