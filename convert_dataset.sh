#!/bin/bash
# Convert dataset to YOLO format with conda environment

set -e

# Activate conda environment
eval "$(conda shell.bash hook)"
conda activate seam_dino

echo "Active conda environment: $CONDA_DEFAULT_ENV"
echo ""

# Default paths
DATA_ROOT="${1:-/home/saketh/10xSim/isaac_sim/data_collection/data_train}"
OUTPUT_DIR="${2:-data/yolo_format_dataset}"

echo "Converting dataset..."
echo "  Data root: $DATA_ROOT"
echo "  Output dir: $OUTPUT_DIR"
echo ""

python convert_color_masks_to_yolo.py \
  --data_root "$DATA_ROOT" \
  --rgb_dir rgb \
  --mask_dir segmentation \
  --output_dir "$OUTPUT_DIR" \
  --train_split 0.8 \
  --min_area 100

echo ""
echo "Dataset conversion completed!"

