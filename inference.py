"""
Inference script using LightlyTrain for DINOv3-based segmentation.
Supports single image, batch processing, and evaluation.
"""

import argparse
import os
import cv2
import numpy as np
import torch
import lightly_train
from pathlib import Path
from tqdm import tqdm


def parse_args():
    parser = argparse.ArgumentParser(description="Run inference with DINOv3 segmentation model")
    
    # Model arguments
    parser.add_argument(
        "--checkpoint",
        type=str,
        required=True,
        help="Path to model checkpoint or model name (e.g., dinov3/vitl16-eomt-inst-coco)"
    )
    
    # Input arguments
    parser.add_argument(
        "--image",
        type=str,
        default=None,
        help="Path to single image for inference"
    )
    parser.add_argument(
        "--image_dir",
        type=str,
        default=None,
        help="Path to directory of images for batch inference"
    )
    parser.add_argument(
        "--data_path",
        type=str,
        default=None,
        help="Path to dataset directory for evaluation"
    )
    parser.add_argument(
        "--val_images",
        type=str,
        default="images/val",
        help="Path to validation images relative to data_path (for evaluation)"
    )
    
    # Output arguments
    parser.add_argument(
        "--output",
        type=str,
        default=None,
        help="Output path for single image inference"
    )
    parser.add_argument(
        "--output_dir",
        type=str,
        default="outputs/inference",
        help="Output directory for batch inference or evaluation"
    )
    parser.add_argument(
        "--save_visualizations",
        action="store_true",
        help="Save visualization images with predictions overlaid"
    )
    
    # Evaluation arguments
    parser.add_argument(
        "--eval",
        action="store_true",
        help="Run evaluation on validation set"
    )
    
    # Visualization arguments
    parser.add_argument(
        "--alpha",
        type=float,
        default=0.6,
        help="Alpha transparency for mask overlay"
    )
    parser.add_argument(
        "--score_threshold",
        type=float,
        default=0.5,
        help="Score threshold for filtering predictions"
    )
    
    return parser.parse_args()


def visualize_predictions(image_path: str, results: dict, output_path: str, alpha: float = 0.6):
    """Visualize predictions on image."""
    import matplotlib.pyplot as plt
    from torchvision.io import read_image
    from torchvision.utils import draw_segmentation_masks
    
    # Load image
    image = read_image(image_path)
    
    # Get masks and labels
    masks = results["masks"]  # (N, H, W) boolean tensor
    labels = results["labels"]  # (N,) tensor of class IDs
    scores = results["scores"]  # (N,) tensor of confidence scores
    
    # Filter by score threshold if scores available
    if scores is not None and len(scores) > 0:
        valid = scores > 0.5  # Use default threshold
        masks = masks[valid]
        labels = labels[valid]
        scores = scores[valid]
    
    # Draw masks
    if len(masks) > 0:
        image_with_masks = draw_segmentation_masks(image, masks, alpha=alpha)
    else:
        image_with_masks = image
    
    # Convert to numpy for saving
    img_np = image_with_masks.permute(1, 2, 0).numpy()
    img_np = (img_np * 255).astype(np.uint8)
    img_bgr = cv2.cvtColor(img_np, cv2.COLOR_RGB2BGR)
    
    # Save
    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    cv2.imwrite(output_path, img_bgr)
    print(f"Saved visualization to: {output_path}")


def inference_single_image(model, image_path: str, output_path: str = None, 
                          save_viz: bool = False, alpha: float = 0.6):
    """Run inference on a single image."""
    print(f"Processing: {image_path}")
    
    # Run prediction
    results = model.predict(image_path)
    
    # Print results
    labels = results["labels"]
    scores = results["scores"] if "scores" in results else None
    masks = results["masks"]
    
    print(f"  Found {len(labels)} instances")
    if scores is not None:
        for i, (label, score) in enumerate(zip(labels, scores)):
            print(f"    Instance {i}: class={label.item()}, score={score.item():.3f}")
    
    # Save visualization if requested
    if save_viz and output_path:
        viz_path = output_path.replace(".png", "_viz.png").replace(".jpg", "_viz.jpg")
        visualize_predictions(image_path, results, viz_path, alpha)
    
    # Save raw predictions if output path provided
    if output_path:
        # Save masks as numpy array
        masks_np = masks.cpu().numpy()
        np.savez(output_path.replace(".png", ".npz").replace(".jpg", ".npz"),
                masks=masks_np, labels=labels.cpu().numpy(), 
                scores=scores.cpu().numpy() if scores is not None else None)
        print(f"  Saved predictions to: {output_path}")
    
    return results


def inference_batch(model, image_dir: str, output_dir: str, save_viz: bool = False, alpha: float = 0.6):
    """Run inference on a batch of images."""
    image_dir = Path(image_dir)
    output_dir = Path(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)
    
    # Find all images
    image_extensions = [".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"]
    image_paths = []
    for ext in image_extensions:
        image_paths.extend(list(image_dir.glob(f"*{ext}")))
        image_paths.extend(list(image_dir.glob(f"*{ext.upper()}")))
    
    if len(image_paths) == 0:
        print(f"No images found in {image_dir}")
        return
    
    print(f"Found {len(image_paths)} images")
    
    # Process each image
    for image_path in tqdm(image_paths, desc="Processing images"):
        output_path = output_dir / f"{image_path.stem}_pred.npz"
        viz_path = output_dir / f"{image_path.stem}_viz.png" if save_viz else None
        
        try:
            results = model.predict(str(image_path))
            
            # Save predictions
            masks = results["masks"]
            labels = results["labels"]
            scores = results["scores"] if "scores" in results else None
            
            np.savez(
                str(output_path),
                masks=masks.cpu().numpy(),
                labels=labels.cpu().numpy(),
                scores=scores.cpu().numpy() if scores is not None else None
            )
            
            # Save visualization
            if save_viz and viz_path:
                visualize_predictions(str(image_path), results, str(viz_path), alpha)
                
        except Exception as e:
            print(f"Error processing {image_path}: {e}")
            continue
    
    print(f"\nProcessed {len(image_paths)} images")
    print(f"Results saved to: {output_dir}")


def evaluate_model(model, data_path: str, val_images: str, output_dir: str):
    """Evaluate model on validation set."""
    print("Evaluation mode - this requires proper dataset setup")
    print("For full evaluation, please use the training script's evaluation functionality")
    print("or implement custom evaluation based on your dataset format.")
    
    # This is a placeholder - full evaluation would require dataset loading
    # and metric computation based on your specific needs
    val_dir = os.path.join(data_path, val_images)
    if os.path.isdir(val_dir):
        print(f"Found validation directory: {val_dir}")
        print("Running batch inference on validation set...")
        inference_batch(model, val_dir, output_dir, save_viz=True)
    else:
        print(f"Validation directory not found: {val_dir}")


def main():
    args = parse_args()
    
    # Load model
    print(f"Loading model from: {args.checkpoint}")
    try:
        model = lightly_train.load_model(args.checkpoint)
        print("Model loaded successfully!")
    except Exception as e:
        print(f"Error loading model: {e}")
        import traceback
        traceback.print_exc()
        return
    
    # Run inference based on mode
    if args.eval:
        # Evaluation mode
        if args.data_path is None:
            print("Error: --data_path required for evaluation mode")
            return
        evaluate_model(model, args.data_path, args.val_images, args.output_dir)
    
    elif args.image_dir:
        # Batch inference mode
        inference_batch(
            model, 
            args.image_dir, 
            args.output_dir,
            save_viz=args.save_visualizations,
            alpha=args.alpha
        )
    
    elif args.image:
        # Single image inference mode
        output_path = args.output or args.image.replace(".jpg", "_pred.npz").replace(".png", "_pred.npz")
        inference_single_image(
            model,
            args.image,
            output_path,
            save_viz=args.save_visualizations,
            alpha=args.alpha
        )
    
    else:
        print("Error: Must specify --image, --image_dir, or --eval")
        return


if __name__ == "__main__":
    main()

