#!/bin/bash
# Run training with conda environment activated

set -e

# Activate conda environment
eval "$(conda shell.bash hook)"
conda activate seam_dino

echo "Active conda environment: $CONDA_DEFAULT_ENV"
echo ""

# Check if dataset is ready
DATA_PATH="${1:-data/yolo_format_dataset}"

if [ ! -d "$DATA_PATH" ]; then
    echo "Error: Dataset directory not found: $DATA_PATH"
    echo ""
    echo "Please convert dataset first:"
    echo "  python convert_color_masks_to_yolo.py \\"
    echo "    --data_root /home/saketh/10xSim/isaac_sim/data_collection/data_train \\"
    echo "    --rgb_dir rgb \\"
    echo "    --mask_dir segmentation \\"
    echo "    --output_dir $DATA_PATH \\"
    echo "    --train_split 0.8"
    exit 1
fi

# Run training
echo "Starting training..."
echo ""

python train_isaac.py \
  --data_path "$DATA_PATH" \
  --output_dir outputs/isaac_sim_experiment \
  --model dinov3/vitb16-eomt-inst-coco \
  --epochs 100 \
  --batch_size 8 \
  --lr 2e-4 \
  --image_size 640 640 \
  --num_workers 4 \
  --tensorboard

echo ""
echo "Training completed!"

