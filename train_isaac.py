"""
Training script for Isaac Sim dataset with DINOv3 and LightlyTrain.
Optimized for 6-class instance segmentation with proper progress tracking.
"""

import argparse
import os
import sys
import lightly_train
from pathlib import Path


# Class definitions
CLASS_NAMES = {
    0: "background",
    1: "wall_base",
    2: "horizontal_seam",
    3: "vertical_seam",
    4: "sprayed_area",
    5: "electrical_outlet",
}

NUM_CLASSES = 6


def parse_args():
    parser = argparse.ArgumentParser(
        description="Train DINOv3 instance segmentation model on Isaac Sim dataset"
    )
    
    # Data arguments
    parser.add_argument(
        "--data_path",
        type=str,
        required=True,
        help="Path to YOLO format dataset directory"
    )
    
    # Model arguments
    parser.add_argument(
        "--model",
        type=str,
        default="dinov3/vitb16-eomt-inst-coco",
        help="Model name. Options: dinov3/vits16-eomt-inst-coco, dinov3/vitb16-eomt-inst-coco, dinov3/vitl16-eomt-inst-coco"
    )
    
    # Training arguments
    parser.add_argument(
        "--output_dir",
        type=str,
        default="outputs/isaac_sim_experiment",
        help="Output directory for checkpoints and logs"
    )
    parser.add_argument(
        "--epochs",
        type=int,
        default=100,
        help="Number of training epochs"
    )
    parser.add_argument(
        "--batch_size",
        type=int,
        default=8,
        help="Batch size per GPU"
    )
    parser.add_argument(
        "--lr",
        type=float,
        default=2e-4,
        help="Learning rate"
    )
    parser.add_argument(
        "--image_size",
        type=int,
        nargs=2,
        default=[640, 640],
        help="Image size (height width)"
    )
    parser.add_argument(
        "--num_workers",
        type=int,
        default=4,
        help="Number of data loading workers"
    )
    
    # Resume training
    parser.add_argument(
        "--resume",
        type=str,
        default=None,
        help="Path to checkpoint to resume from"
    )
    parser.add_argument(
        "--resume_interrupted",
        action="store_true",
        help="Resume interrupted training from last checkpoint"
    )
    
    # Loggingcd
    parser.add_argument(
        "--tensorboard",
        action="store_true",
        default=True,
        help="Enable TensorBoard logging"
    )
    
    return parser.parse_args()


def main():
    args = parse_args()
    
    # Validate data path
    data_path = Path(args.data_path)
    if not data_path.exists():
        print(f"Error: Data path does not exist: {data_path}")
        sys.exit(1)
    
    # Check for required directories
    train_img_dir = data_path / "images" / "train"
    val_img_dir = data_path / "images" / "val"
    
    if not train_img_dir.exists():
        print(f"Error: Training images directory not found: {train_img_dir}")
        sys.exit(1)
    
    if not val_img_dir.exists():
        print(f"Error: Validation images directory not found: {val_img_dir}")
        sys.exit(1)
    
    # Count images
    train_images = list(train_img_dir.glob("*.jpg")) + list(train_img_dir.glob("*.png"))
    val_images = list(val_img_dir.glob("*.jpg")) + list(val_img_dir.glob("*.png"))
    
    print("=" * 70)
    print("DINOv3 Instance Segmentation Training - Isaac Sim Dataset")
    print("=" * 70)
    print(f"\nDataset Configuration:")
    print(f"  Data path: {data_path}")
    print(f"  Training images: {len(train_images)}")
    print(f"  Validation images: {len(val_images)}")
    print(f"  Number of classes: {NUM_CLASSES}")
    print(f"  Classes: {list(CLASS_NAMES.values())}")
    
    print(f"\nModel Configuration:")
    print(f"  Model: {args.model}")
    print(f"  Output directory: {args.output_dir}")
    
    print(f"\nTraining Configuration:")
    print(f"  Epochs: {args.epochs}")
    print(f"  Batch size: {args.batch_size}")
    print(f"  Learning rate: {args.lr}")
    print(f"  Image size: {args.image_size[0]}x{args.image_size[1]}")
    print(f"  Workers: {args.num_workers}")
    
    if args.resume:
        print(f"  Resuming from: {args.resume}")
    elif args.resume_interrupted:
        print(f"  Resuming interrupted training")
    
    print("=" * 70)
    print("\nStarting training...\n")
    
    # Prepare data configuration
    data_config = {
        "path": str(data_path),
        "train": "images/train",
        "val": "images/val",
        "names": CLASS_NAMES,
    }
    
    # Model configuration
    model_name = args.resume if args.resume else args.model
    
    # Transform arguments
    transform_args = {
        "image_size": tuple(args.image_size),
    }
    
    # Logger configuration
    logger_args = {}
    if args.tensorboard:
        logger_args["tensorboard"] = {}
    
    # Prepare training configuration
    # Based on LightlyTrain documentation: https://docs.lightly.ai/train/stable/instance_segmentation.html
    train_kwargs = {
        "out": args.output_dir,
        "model": model_name,
        "data": data_config,
        "batch_size": args.batch_size,
    }
    
    # Add transform args if provided
    if transform_args:
        train_kwargs["transform_args"] = transform_args
    
    # Add logger args if provided
    if logger_args:
        train_kwargs["logger_args"] = logger_args
    
    # Add model args for training hyperparameters
    # Learning rate and other model-specific training parameters
    train_kwargs["model_args"] = {
        "lr": args.lr,
    }
    
    # Add loader args to control num_workers
    train_kwargs["loader_args"] = {
        "num_workers": args.num_workers,
    }
    
    # Handle existing output directory
    if args.resume_interrupted:
        train_kwargs["resume_interrupted"] = True
    else:
        # Check if output directory exists
        output_path = Path(args.output_dir)
        if output_path.exists():
            # Check if there are checkpoints to resume from
            checkpoint_dir = output_path / "checkpoints"
            has_checkpoints = checkpoint_dir.exists() and any(checkpoint_dir.glob("*.ckpt"))
            
            if has_checkpoints:
                print(f"\n⚠️  Output directory exists with checkpoints.")
                print("   Auto-resuming from checkpoint...")
                train_kwargs["resume_interrupted"] = True
            else:
                # Directory exists but no checkpoints - use timestamped directory
                import time
                new_output_dir = f"{args.output_dir}_{int(time.time())}"
                print(f"\n⚠️  Output directory '{args.output_dir}' exists but has no checkpoints.")
                print(f"   Using new directory: {new_output_dir}")
                train_kwargs["out"] = new_output_dir
    
    # Start training
    try:
        print("Initializing training...")
        print(f"Calling: lightly_train.train_instance_segmentation with:")
        print(f"  out: {train_kwargs['out']}")
        print(f"  model: {train_kwargs['model']}")
        print(f"  data: {train_kwargs['data']}")
        print(f"  batch_size: {train_kwargs.get('batch_size', 'auto')}")
        if 'model_args' in train_kwargs:
            print(f"  model_args: {train_kwargs['model_args']}")
        if 'transform_args' in train_kwargs:
            print(f"  transform_args: {train_kwargs['transform_args']}")
        print()
        
        lightly_train.train_instance_segmentation(**train_kwargs)
        
        print("\n" + "=" * 70)
        print("Training completed successfully!")
        print("=" * 70)
        print(f"\nBest model: {args.output_dir}/exported_models/exported_best.pt")
        print(f"Last model: {args.output_dir}/exported_models/exported_last.pt")
        print(f"\nView training logs with:")
        print(f"  tensorboard --logdir {args.output_dir}")
        print("=" * 70)
        
    except KeyboardInterrupt:
        print("\n\nTraining interrupted by user.")
        print(f"Checkpoint saved. Resume with: --resume_interrupted")
        sys.exit(0)
    except Exception as e:
        print(f"\nError during training: {e}")
        import traceback
        traceback.print_exc()
        sys.exit(1)


if __name__ == "__main__":
    main()

