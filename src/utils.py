"""
Utility functions for training and evaluation.
"""

import torch
import numpy as np
import cv2
from typing import Tuple, Dict, List
import os


def compute_iou(pred: torch.Tensor, target: torch.Tensor, num_classes: int, ignore_index: int = -1) -> torch.Tensor:
    """
    Compute IoU for each class.
    
    Args:
        pred: Predicted segmentation mask (B, H, W) or (B, num_classes, H, W)
        target: Ground truth mask (B, H, W)
        num_classes: Number of classes
        ignore_index: Index to ignore in target
    
    Returns:
        IoU per class (num_classes,)
    """
    if pred.dim() == 4:
        # (B, num_classes, H, W) -> (B, H, W)
        pred = pred.argmax(dim=1)
    
    pred = pred.flatten()
    target = target.flatten()
    
    # Ignore pixels
    valid = (target != ignore_index)
    pred = pred[valid]
    target = target[valid]
    
    ious = []
    for cls in range(num_classes):
        pred_cls = (pred == cls)
        target_cls = (target == cls)
        
        intersection = (pred_cls & target_cls).sum().float()
        union = (pred_cls | target_cls).sum().float()
        
        if union == 0:
            iou = torch.tensor(1.0 if intersection == 0 else 0.0)
        else:
            iou = intersection / union
        
        ious.append(iou)
    
    return torch.stack(ious)


def compute_pixel_accuracy(pred: torch.Tensor, target: torch.Tensor, ignore_index: int = -1) -> float:
    """
    Compute pixel accuracy.
    
    Args:
        pred: Predicted segmentation mask (B, H, W) or (B, num_classes, H, W)
        target: Ground truth mask (B, H, W)
        ignore_index: Index to ignore in target
    
    Returns:
        Pixel accuracy
    """
    if pred.dim() == 4:
        pred = pred.argmax(dim=1)
    
    valid = (target != ignore_index)
    correct = (pred == target) & valid
    
    return correct.sum().float() / valid.sum().float()


def compute_dice(pred: torch.Tensor, target: torch.Tensor, num_classes: int = 1, threshold: float = 0.5) -> torch.Tensor:
    """
    Compute Dice coefficient.
    
    Args:
        pred: Predicted logits (B, num_classes, H, W) or (B, 1, H, W)
        target: Ground truth mask (B, H, W) or (B, 1, H, W)
        num_classes: Number of classes
        threshold: Threshold for binary classification
    
    Returns:
        Dice coefficient
    """
    if pred.dim() == 4 and pred.shape[1] > 1:
        # Multi-class: use argmax
        pred_binary = pred.argmax(dim=1, keepdim=True)
    else:
        # Binary: apply sigmoid and threshold
        pred_binary = (torch.sigmoid(pred) > threshold).float()
    
    if target.dim() == 4:
        target = target.squeeze(1)
    if pred_binary.dim() == 4:
        pred_binary = pred_binary.squeeze(1)
    
    # Flatten
    pred_flat = pred_binary.flatten()
    target_flat = target.flatten()
    
    intersection = (pred_flat * target_flat).sum()
    union = pred_flat.sum() + target_flat.sum()
    
    dice = (2.0 * intersection + 1e-6) / (union + 1e-6)
    return dice


def tensor_to_image(tensor: torch.Tensor, mean: Tuple[float, ...] = (0.485, 0.456, 0.406),
                    std: Tuple[float, ...] = (0.229, 0.224, 0.225)) -> np.ndarray:
    """
    Convert normalized tensor to RGB image.
    
    Args:
        tensor: Normalized tensor (C, H, W) or (B, C, H, W)
        mean: Normalization mean
        std: Normalization std
    
    Returns:
        RGB image (H, W, 3) as uint8
    """
    if tensor.dim() == 4:
        tensor = tensor[0]
    
    # Denormalize
    tensor = tensor.clone()
    for t, m, s in zip(tensor, mean, std):
        t.mul_(s).add_(m)
    
    # Clamp and convert
    tensor = torch.clamp(tensor, 0, 1)
    img = tensor.permute(1, 2, 0).cpu().numpy()
    img = (img * 255).astype(np.uint8)
    
    return img


def mask_to_image(mask: torch.Tensor, num_classes: int = 2, colormap: str = "viridis") -> np.ndarray:
    """
    Convert segmentation mask to colored image.
    
    Args:
        mask: Segmentation mask (H, W) or (1, H, W) or (B, 1, H, W)
        num_classes: Number of classes
        colormap: Colormap name
    
    Returns:
        Colored mask (H, W, 3) as uint8
    """
    import matplotlib.pyplot as plt
    
    if mask.dim() == 4:
        mask = mask[0]
    if mask.dim() == 3:
        mask = mask.squeeze(0)
    
    mask_np = mask.cpu().numpy().astype(np.uint8)
    
    if num_classes == 2:
        # Binary: use grayscale
        mask_img = (mask_np * 255).astype(np.uint8)
        mask_img = cv2.cvtColor(mask_img, cv2.COLOR_GRAY2RGB)
    else:
        # Multi-class: use colormap
        cmap = plt.get_cmap(colormap)
        mask_img = cmap(mask_np / (num_classes - 1))[:, :, :3]
        mask_img = (mask_img * 255).astype(np.uint8)
    
    return mask_img


def save_prediction_visualization(
    image: torch.Tensor,
    pred: torch.Tensor,
    target: torch.Tensor,
    save_path: str,
    num_classes: int = 2,
):
    """
    Save visualization of prediction, target, and overlay.
    
    Args:
        image: Input image tensor (C, H, W)
        pred: Prediction logits (num_classes, H, W) or (1, H, W)
        target: Target mask (H, W) or (1, H, W)
        save_path: Path to save visualization
        num_classes: Number of classes
    """
    # Convert to numpy
    img_rgb = tensor_to_image(image)
    
    # Get predictions
    if pred.dim() == 3 and pred.shape[0] > 1:
        pred_mask = pred.argmax(dim=0).cpu().numpy()
    else:
        pred_mask = (torch.sigmoid(pred) > 0.5).squeeze().cpu().numpy().astype(np.uint8)
    
    if target.dim() == 3:
        target_mask = target.squeeze().cpu().numpy().astype(np.uint8)
    else:
        target_mask = target.cpu().numpy().astype(np.uint8)
    
    # Create visualization
    pred_colored = mask_to_image(torch.from_numpy(pred_mask), num_classes)
    target_colored = mask_to_image(torch.from_numpy(target_mask), num_classes)
    
    # Create overlay
    overlay = cv2.addWeighted(img_rgb, 0.6, pred_colored, 0.4, 0)
    
    # Concatenate horizontally
    vis = np.concatenate([img_rgb, target_colored, pred_colored, overlay], axis=1)
    
    # Save
    os.makedirs(os.path.dirname(save_path), exist_ok=True)
    cv2.imwrite(save_path, cv2.cvtColor(vis, cv2.COLOR_RGB2BGR))


def load_checkpoint(model: torch.nn.Module, checkpoint_path: str, optimizer: torch.optim.Optimizer = None,
                   device: str = "cuda") -> Dict:
    """
    Load checkpoint.
    
    Args:
        model: Model to load weights into
        checkpoint_path: Path to checkpoint
        optimizer: Optional optimizer to load state
        device: Device to load on
    
    Returns:
        Dictionary with loaded information
    """
    checkpoint = torch.load(checkpoint_path, map_location=device)
    
    if "state_dict" in checkpoint:
        model.load_state_dict(checkpoint["state_dict"])
    else:
        model.load_state_dict(checkpoint)
    
    result = {"epoch": checkpoint.get("epoch", 0)}
    
    if optimizer is not None and "optimizer" in checkpoint:
        optimizer.load_state_dict(checkpoint["optimizer"])
        result["optimizer"] = True
    
    return result


def save_checkpoint(model: torch.nn.Module, optimizer: torch.optim.Optimizer, epoch: int,
                   save_path: str, is_best: bool = False, metrics: Dict = None):
    """
    Save checkpoint.
    
    Args:
        model: Model to save
        optimizer: Optimizer state
        epoch: Current epoch
        save_path: Path to save checkpoint
        is_best: Whether this is the best model
        metrics: Optional metrics to save
    """
    checkpoint = {
        "epoch": epoch,
        "state_dict": model.state_dict(),
        "optimizer": optimizer.state_dict(),
    }
    
    if metrics is not None:
        checkpoint["metrics"] = metrics
    
    torch.save(checkpoint, save_path)
    
    if is_best:
        best_path = save_path.replace(".pth", "_best.pth")
        torch.save(checkpoint, best_path)

