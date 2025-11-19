"""
Custom dataset implementation for semantic segmentation with DINOv3.
Supports flexible directory structures for custom datasets.
"""

import os
from typing import List, Tuple, Optional, Callable
import cv2
import numpy as np
import torch
import torch.utils.data as data
from PIL import Image
import torchvision.transforms.functional as TF
from torchvision.transforms import InterpolationMode

# ImageNet normalization constants
IMAGENET_MEAN = (0.485, 0.456, 0.406)
IMAGENET_STD = (0.229, 0.224, 0.225)

# Supported image extensions
SUPPORTED_IMG_EXTS = (".png", ".jpg", ".jpeg", ".bmp", ".tif", ".tiff")


class SegmentationTransform:
    """Transform for segmentation data with augmentation support."""
    
    def __init__(
        self,
        size: Tuple[int, int] = (512, 512),
        mean: Tuple[float, ...] = IMAGENET_MEAN,
        std: Tuple[float, ...] = IMAGENET_STD,
        is_train: bool = True,
        flip_prob: float = 0.5,
        mask_threshold: float = 0.5,
    ):
        self.size = size  # (H, W)
        self.mean = mean
        self.std = std
        self.is_train = is_train
        self.flip_prob = flip_prob
        self.mask_threshold = mask_threshold
    
    def __call__(self, img_bgr: np.ndarray, mask: np.ndarray) -> Tuple[torch.Tensor, torch.Tensor]:
        """Apply transforms to image and mask."""
        # Convert BGR to RGB
        img_rgb = cv2.cvtColor(img_bgr, cv2.COLOR_BGR2RGB)
        img_pil = Image.fromarray(img_rgb)
        
        # Resize image
        img_resized = TF.resize(
            img_pil, self.size,
            interpolation=InterpolationMode.BICUBIC, antialias=True
        )
        
        # Convert to tensor and normalize
        img_t = TF.to_tensor(img_resized)
        img_t = TF.normalize(img_t, self.mean, self.std)
        
        # Process mask
        if len(mask.shape) == 3:
            # Multi-channel mask
            mask_pil = [Image.fromarray(mask[..., c]) for c in range(mask.shape[2])]
            mask_resized = [
                TF.resize(m, self.size, interpolation=InterpolationMode.NEAREST)
                for m in mask_pil
            ]
            mask_t = torch.stack([TF.to_tensor(m)[0] for m in mask_resized], dim=0).float()
        else:
            # Single channel mask
            mask_pil = Image.fromarray(mask)
            mask_resized = TF.resize(mask_pil, self.size, interpolation=InterpolationMode.NEAREST)
            mask_t = TF.to_tensor(mask_resized)[0:1].float()
        
        # Binarize mask
        mask_t = (mask_t > self.mask_threshold).float()
        
        # Data augmentation for training
        if self.is_train and np.random.random() < self.flip_prob:
            img_t = TF.hflip(img_t)
            mask_t = TF.hflip(mask_t)
        
        return img_t, mask_t


def _list_files(dir_path: str, exts: Tuple[str, ...]) -> List[str]:
    """List all files with given extensions in directory."""
    out = []
    for root, _, files in os.walk(dir_path):
        for f in files:
            if os.path.splitext(f)[1].lower() in exts:
                out.append(os.path.join(root, f))
    out.sort()
    return out


def _swap_dir_keep_name(
    path: str,
    src_dir_name: str,
    dst_dir_name: str,
    dst_ext: Optional[str] = None
) -> str:
    """Swap directory name in path while keeping filename."""
    parts = path.replace("\\", "/").split("/")
    try:
        i = parts.index(src_dir_name)
    except ValueError:
        raise RuntimeError(f"Directory name '{src_dir_name}' not found in path: {path}")
    parts[i] = dst_dir_name
    dst_path = "/".join(parts)
    if dst_ext is not None:
        base, _ = os.path.splitext(dst_path)
        dst_path = base + dst_ext
    return dst_path


class CustomSegmentationDataset(data.Dataset):
    """
    Custom dataset for semantic segmentation.
    
    Expected directory structure:
        root/
            train/
                images/  (or custom name via img_dir_name)
                    img1.jpg
                    img2.jpg
                masks/   (or custom name via mask_dir_name)
                    img1.png
                    img2.png
            val/
                images/
                    ...
                masks/
                    ...
    """
    
    def __init__(
        self,
        root: str,
        split: str = "train",
        img_dir_name: str = "images",
        mask_dir_name: str = "masks",
        img_exts: Tuple[str, ...] = SUPPORTED_IMG_EXTS,
        mask_ext: Optional[str] = None,
        transform: Optional[Callable] = None,
        strict_pair: bool = True,
    ):
        """
        Args:
            root: Root directory containing train/val splits
            split: Dataset split ('train' or 'val')
            img_dir_name: Name of image directory
            mask_dir_name: Name of mask directory
            img_exts: Supported image extensions
            mask_ext: Specific mask extension (if None, tries to match image extension)
            transform: Transform to apply
            strict_pair: If True, raises error if mask not found
        """
        super().__init__()
        self.root = root
        self.split = split
        self.img_dir_name = img_dir_name
        self.mask_dir_name = mask_dir_name
        self.img_dir = os.path.join(root, split, img_dir_name)
        self.mask_dir = os.path.join(root, split, mask_dir_name)
        self.mask_ext = mask_ext
        self.transform = transform
        self.strict_pair = strict_pair
        
        # Check directories exist
        if not os.path.isdir(self.img_dir):
            raise FileNotFoundError(f"Image directory not found: {self.img_dir}")
        if not os.path.isdir(self.mask_dir):
            raise FileNotFoundError(f"Mask directory not found: {self.mask_dir}")
        
        # List image files
        self.img_paths = _list_files(self.img_dir, img_exts)
        if len(self.img_paths) == 0:
            raise RuntimeError(f"No images found in {self.img_dir}")
        
        # Match images with masks
        self.pairs: List[Tuple[str, str]] = []
        for img_path in self.img_paths:
            mask_path = _swap_dir_keep_name(
                img_path, self.img_dir_name, self.mask_dir_name, self.mask_ext
            )
            
            # Try to find mask file
            if not os.path.isfile(mask_path) and self.mask_ext is None:
                base, _ = os.path.splitext(mask_path)
                found = False
                for ext in SUPPORTED_IMG_EXTS:
                    candidate = base + ext
                    if os.path.isfile(candidate):
                        mask_path = candidate
                        found = True
                        break
                if not found and self.strict_pair:
                    raise FileNotFoundError(f"Mask file not found for: {img_path}")
                elif not found:
                    continue
            elif not os.path.isfile(mask_path) and self.strict_pair:
                raise FileNotFoundError(f"Mask file not found: {mask_path}")
            elif not os.path.isfile(mask_path):
                continue
            
            self.pairs.append((img_path, mask_path))
        
        if len(self.pairs) == 0:
            raise RuntimeError(f"No valid (image, mask) pairs found in {self.split} set!")
        
        print(f"Found {len(self.pairs)} image-mask pairs in {split} set")
    
    def __len__(self) -> int:
        return len(self.pairs)
    
    def __getitem__(self, idx: int) -> Tuple[torch.Tensor, torch.Tensor, dict]:
        """Get item from dataset."""
        img_path, mask_path = self.pairs[idx]
        
        # Load image (BGR format from OpenCV)
        img = cv2.imread(img_path, cv2.IMREAD_COLOR)
        if img is None:
            raise RuntimeError(f"Failed to read image: {img_path}")
        
        # Load mask (grayscale)
        mask = cv2.imread(mask_path, cv2.IMREAD_GRAYSCALE)
        if mask is None:
            raise RuntimeError(f"Failed to read mask: {mask_path}")
        
        # Convert mask to (H, W, 1) if needed
        if len(mask.shape) == 2:
            mask = mask[..., None]
        
        # Apply transforms
        if self.transform is not None:
            img_t, mask_t = self.transform(img, mask)
        else:
            # Default: convert to RGB, normalize, and binarize
            img_rgb = cv2.cvtColor(img, cv2.COLOR_BGR2RGB)
            img_t = torch.from_numpy(img_rgb).permute(2, 0, 1).float() / 255.0
            mask_t = torch.from_numpy(mask).permute(2, 0, 1).float() / 255.0
            mask_t = (mask_t > 0.5).float()
        
        # Metadata
        meta = {
            "img_path": img_path,
            "mask_path": mask_path,
            "id": os.path.splitext(os.path.basename(img_path))[0],
        }
        
        return img_t, mask_t, meta

