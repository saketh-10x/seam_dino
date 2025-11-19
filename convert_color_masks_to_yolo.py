"""
Convert color-coded RGB segmentation masks to YOLO format for LightlyTrain.
Handles RGB color-coded masks with specific color mappings.
"""

import argparse
import os
import cv2
import numpy as np
from pathlib import Path
from tqdm import tqdm
import shutil


# Color mappings (BGR format for OpenCV)
COLOR_MAPPINGS = {
    0: (0, 0, 0),           # Background - Black
    1: (128, 128, 128),     # Wall Base - Gray
    2: (0, 255, 255),       # Horizontal Seam - Yellow (BGR)
    3: (255, 255, 0),       # Vertical Seam - Cyan (BGR)
    4: (0, 255, 0),         # Sprayed Area - Green
    5: (0, 0, 255),         # Electrical Outlet - Red (BGR)
}

CLASS_NAMES = {
    0: "background",
    1: "wall_base",
    2: "horizontal_seam",
    3: "vertical_seam",
    4: "sprayed_area",
    5: "electrical_outlet",
}


def rgb_to_class_mask(mask_rgb: np.ndarray, color_mappings: dict) -> np.ndarray:
    """
    Convert RGB color-coded mask to class index mask.
    
    Args:
        mask_rgb: RGB mask (H, W, 3) in BGR format
        color_mappings: Dictionary mapping class_id to (B, G, R) color
    
    Returns:
        Class mask (H, W) with class indices
    """
    h, w = mask_rgb.shape[:2]
    class_mask = np.zeros((h, w), dtype=np.uint8)
    
    for class_id, color in color_mappings.items():
        # Create mask for this color (with tolerance for slight variations)
        color_mask = np.all(np.abs(mask_rgb - np.array(color)) < 5, axis=2)
        class_mask[color_mask] = class_id
    
    return class_mask


def mask_to_polygons(mask: np.ndarray, class_id: int, min_area: int = 100) -> list:
    """
    Convert a binary mask to polygon coordinates in normalized YOLO format.
    
    Args:
        mask: Binary mask (H, W) with values 0 or 1
        class_id: Class ID for this mask
        min_area: Minimum area for a polygon to be included
    
    Returns:
        List of polygon strings in YOLO format
    """
    polygons = []
    h, w = mask.shape
    
    # Find contours
    contours, _ = cv2.findContours(
        (mask * 255).astype(np.uint8),
        cv2.RETR_EXTERNAL,
        cv2.CHAIN_APPROX_SIMPLE
    )
    
    for contour in contours:
        # Filter by area
        area = cv2.contourArea(contour)
        if area < min_area:
            continue
        
        # Simplify contour
        epsilon = 0.002 * cv2.arcLength(contour, True)
        approx = cv2.approxPolyDP(contour, epsilon, True)
        
        if len(approx) < 3:  # Need at least 3 points for a polygon
            continue
        
        # Normalize coordinates to [0, 1]
        polygon = approx.reshape(-1, 2).astype(float)
        polygon[:, 0] /= w  # Normalize x
        polygon[:, 1] /= h  # Normalize y
        
        # Clamp to [0, 1]
        polygon = np.clip(polygon, 0.0, 1.0)
        
        # Convert to string format: "class_id x1 y1 x2 y2 ..."
        coords = " ".join([f"{x:.6f} {y:.6f}" for x, y in polygon])
        polygon_str = f"{class_id} {coords}"
        polygons.append(polygon_str)
    
    return polygons


def convert_color_mask_to_yolo(
    mask_path: str,
    output_path: str,
    color_mappings: dict,
    min_area: int = 100,
    skip_background: bool = True
):
    """
    Convert color-coded RGB mask to YOLO format annotation file.
    
    Args:
        mask_path: Path to RGB mask image
        output_path: Path to save YOLO annotation file
        color_mappings: Dictionary mapping class_id to (B, G, R) color
        min_area: Minimum area for a polygon
        skip_background: Whether to skip background class (class 0)
    """
    # Load mask (BGR format)
    mask_bgr = cv2.imread(mask_path, cv2.IMREAD_COLOR)
    if mask_bgr is None:
        raise ValueError(f"Could not load mask: {mask_path}")
    
    # Convert to class mask
    class_mask = rgb_to_class_mask(mask_bgr, color_mappings)
    
    # Collect all polygons
    all_polygons = []
    
    for class_id in sorted(color_mappings.keys()):
        if skip_background and class_id == 0:
            continue
        
        # Extract binary mask for this class
        class_binary = (class_mask == class_id).astype(np.uint8)
        
        # Skip if no pixels of this class
        if np.sum(class_binary) == 0:
            continue
        
        # Convert to polygons
        polygons = mask_to_polygons(class_binary, class_id=class_id, min_area=min_area)
        all_polygons.extend(polygons)
    
    # Write YOLO format file
    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    with open(output_path, 'w') as f:
        for polygon in all_polygons:
            f.write(polygon + '\n')
    
    return len(all_polygons)


def prepare_dataset(
    data_root: str,
    rgb_dir: str,
    mask_dir: str,
    output_dir: str,
    train_split: float = 0.8,
    color_mappings: dict = None,
    min_area: int = 100
):
    """
    Prepare dataset in YOLO format with train/val split.
    
    Args:
        data_root: Root directory of dataset
        rgb_dir: Directory containing RGB images
        mask_dir: Directory containing segmentation masks
        output_dir: Output directory for YOLO format dataset
        train_split: Fraction of data for training (0-1)
        color_mappings: Color to class mapping
        min_area: Minimum area for polygons
    """
    if color_mappings is None:
        color_mappings = COLOR_MAPPINGS
    
    rgb_dir = Path(rgb_dir) if os.path.isabs(rgb_dir) else Path(data_root) / rgb_dir
    mask_dir = Path(mask_dir) if os.path.isabs(mask_dir) else Path(data_root) / mask_dir
    output_dir = Path(output_dir)
    
    # Create output directories
    train_img_dir = output_dir / "images" / "train"
    val_img_dir = output_dir / "images" / "val"
    train_label_dir = output_dir / "labels" / "train"
    val_label_dir = output_dir / "labels" / "val"
    
    for d in [train_img_dir, val_img_dir, train_label_dir, val_label_dir]:
        d.mkdir(parents=True, exist_ok=True)
    
    # Find all RGB images
    rgb_files = sorted(list(rgb_dir.glob("*.jpg")) + list(rgb_dir.glob("*.png")))
    
    if len(rgb_files) == 0:
        raise ValueError(f"No images found in {rgb_dir}")
    
    print(f"Found {len(rgb_files)} images")
    
    # Split train/val
    np.random.seed(42)
    indices = np.random.permutation(len(rgb_files))
    train_size = int(len(rgb_files) * train_split)
    train_indices = indices[:train_size]
    val_indices = indices[train_size:]
    
    print(f"Train: {len(train_indices)}, Val: {len(val_indices)}")
    
    # Process training set
    print("\nProcessing training set...")
    train_polygons = 0
    for idx in tqdm(train_indices, desc="Train"):
        rgb_file = rgb_files[idx]
        
        # Find corresponding mask file
        # Try different naming patterns
        mask_file = None
        for pattern in [
            mask_dir / rgb_file.name.replace("rgb_", "segmentation_").replace(".jpg", ".png"),
            mask_dir / rgb_file.name.replace(".jpg", ".png"),
            mask_dir / (rgb_file.stem + ".png"),
        ]:
            if pattern.exists():
                mask_file = pattern
                break
        
        if mask_file is None or not mask_file.exists():
            print(f"Warning: No mask found for {rgb_file.name}, skipping")
            continue
        
        # Copy image
        shutil.copy2(rgb_file, train_img_dir / rgb_file.name)
        
        # Convert mask to YOLO format
        label_file = train_label_dir / (rgb_file.stem + ".txt")
        try:
            num_polygons = convert_color_mask_to_yolo(
                str(mask_file),
                str(label_file),
                color_mappings,
                min_area=min_area
            )
            train_polygons += num_polygons
        except Exception as e:
            print(f"Error converting {mask_file}: {e}")
            continue
    
    # Process validation set
    print("\nProcessing validation set...")
    val_polygons = 0
    for idx in tqdm(val_indices, desc="Val"):
        rgb_file = rgb_files[idx]
        
        # Find corresponding mask file
        mask_file = None
        for pattern in [
            mask_dir / rgb_file.name.replace("rgb_", "segmentation_").replace(".jpg", ".png"),
            mask_dir / rgb_file.name.replace(".jpg", ".png"),
            mask_dir / (rgb_file.stem + ".png"),
        ]:
            if pattern.exists():
                mask_file = pattern
                break
        
        if mask_file is None or not mask_file.exists():
            print(f"Warning: No mask found for {rgb_file.name}, skipping")
            continue
        
        # Copy image
        shutil.copy2(rgb_file, val_img_dir / rgb_file.name)
        
        # Convert mask to YOLO format
        label_file = val_label_dir / (rgb_file.stem + ".txt")
        try:
            num_polygons = convert_color_mask_to_yolo(
                str(mask_file),
                str(label_file),
                color_mappings,
                min_area=min_area
            )
            val_polygons += num_polygons
        except Exception as e:
            print(f"Error converting {mask_file}: {e}")
            continue
    
    print("\n" + "=" * 60)
    print("Dataset preparation complete!")
    print(f"  Training images: {len(train_indices)}")
    print(f"  Training polygons: {train_polygons}")
    print(f"  Validation images: {len(val_indices)}")
    print(f"  Validation polygons: {val_polygons}")
    print(f"  Output directory: {output_dir}")
    print("=" * 60)
    
    return output_dir


def main():
    parser = argparse.ArgumentParser(
        description="Convert color-coded RGB masks to YOLO format and prepare dataset"
    )
    
    parser.add_argument(
        "--data_root",
        type=str,
        required=True,
        help="Root directory of dataset"
    )
    parser.add_argument(
        "--rgb_dir",
        type=str,
        default="rgb",
        help="Directory containing RGB images (relative to data_root or absolute)"
    )
    parser.add_argument(
        "--mask_dir",
        type=str,
        default="segmentation",
        help="Directory containing segmentation masks (relative to data_root or absolute)"
    )
    parser.add_argument(
        "--output_dir",
        type=str,
        required=True,
        help="Output directory for YOLO format dataset"
    )
    parser.add_argument(
        "--train_split",
        type=float,
        default=0.8,
        help="Fraction of data for training (0-1)"
    )
    parser.add_argument(
        "--min_area",
        type=int,
        default=100,
        help="Minimum area for a polygon to be included"
    )
    
    args = parser.parse_args()
    
    prepare_dataset(
        data_root=args.data_root,
        rgb_dir=args.rgb_dir,
        mask_dir=args.mask_dir,
        output_dir=args.output_dir,
        train_split=args.train_split,
        color_mappings=COLOR_MAPPINGS,
        min_area=args.min_area
    )


if __name__ == "__main__":
    main()

