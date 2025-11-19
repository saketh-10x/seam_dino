#!/bin/bash
# Complete setup script: conda environment + verification

set -e

echo "=========================================="
echo "DINOv3 Instance Segmentation Setup"
echo "=========================================="
echo ""

# Check if conda is available
if ! command -v conda &> /dev/null; then
    echo "Error: conda is not installed or not in PATH"
    echo "Please install Anaconda or Miniconda first"
    exit 1
fi

# Check if environment exists
if conda env list | grep -q "^seam_dino "; then
    echo "Conda environment 'seam_dino' already exists"
    echo "Activating environment..."
    eval "$(conda shell.bash hook)"
    conda activate seam_dino
else
    echo "Creating conda environment..."
    conda env create -f environment.yml
    eval "$(conda shell.bash hook)"
    conda activate seam_dino
fi

echo ""
echo "Active conda environment: $CONDA_DEFAULT_ENV"
echo ""

# Check Python version
echo "Checking Python version..."
python_version=$(python --version 2>&1 | awk '{print $2}')
echo "Python version: $python_version"
echo ""

# Install any additional pip packages if needed
echo "Installing/updating pip packages..."
pip install -q --upgrade pip
pip install -q -r requirements.txt
echo ""

# Verify installation
echo "Verifying installation..."
python verify_setup.py
verification_status=$?
echo ""

# Check script syntax
echo "Checking script syntax..."
python -m py_compile train_isaac.py convert_color_masks_to_yolo.py
echo "✓ Scripts compile successfully"
echo ""

if [ $verification_status -eq 0 ]; then
    echo "=========================================="
    echo "✓ Setup complete! Ready to train."
    echo "=========================================="
    echo ""
    echo "Next steps:"
    echo "1. Convert dataset:"
    echo "   python convert_color_masks_to_yolo.py \\"
    echo "     --data_root /home/saketh/10xSim/isaac_sim/data_collection/data_train \\"
    echo "     --rgb_dir rgb \\"
    echo "     --mask_dir segmentation \\"
    echo "     --output_dir data/yolo_format_dataset \\"
    echo "     --train_split 0.8"
    echo ""
    echo "2. Train model:"
    echo "   python train_isaac.py \\"
    echo "     --data_path data/yolo_format_dataset \\"
    echo "     --output_dir outputs/isaac_sim_experiment \\"
    echo "     --model dinov3/vitb16-eomt-inst-coco \\"
    echo "     --epochs 100 \\"
    echo "     --batch_size 8 \\"
    echo "     --lr 2e-4 \\"
    echo "     --image_size 640 640"
    echo ""
else
    echo "=========================================="
    echo "✗ Setup incomplete. Please fix issues above."
    echo "=========================================="
    exit 1
fi
