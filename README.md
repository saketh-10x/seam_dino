# DINOv3 Instance Segmentation Training

Training instance segmentation models using DINOv3 backbone with LightlyTrain for the Isaac Sim dataset.

## Quick Start

### Step 1: Setup Conda Environment (One-time)

```bash
cd /home/saketh/seam_dino
bash setup_and_verify.sh
```

This script will:
- Create conda environment `seam_dino`
- Install all dependencies (PyTorch, LightlyTrain, OpenCV, etc.)
- Verify installation
- Check script syntax

**Expected output:** "✓ Setup complete! Ready to train."

### Step 2: Download Dataset from AWS S3

The dataset is stored in AWS S3. Download it to your local machine:

```bash
# Create data directory
mkdir -p /root/sim_ws/src/10xSim/isaac_sim/data_collection/data_train

# Download RGB images
cd /root/sim_ws/src/10xSim/isaac_sim/data_collection/data_train
aws s3 sync s3://sim-synthetic-data/rgb/ ./rgb/

# Download segmentation masks
aws s3 sync s3://sim-synthetic-data/segmentation/ ./segmentation/
```

**Note:** Make sure you have AWS CLI configured with appropriate credentials.

### Step 3: Convert Dataset to YOLO Format

```bash
bash convert_dataset.sh
```

This script will:
- Read RGB images from `/home/saketh/10xSim/isaac_sim/data_collection/data_train/rgb/`
- Read segmentation masks from `/home/saketh/10xSim/isaac_sim/data_collection/data_train/segmentation/`
- Convert color-coded masks to YOLO polygon format
- Split into 80% train / 20% validation
- Create organized directory structure in `data/yolo_format_dataset/`

**Custom paths:**
```bash
bash convert_dataset.sh /path/to/data_root /path/to/output_dir
```

### Step 4: Train Model

```bash
bash run_training.sh
```

This script will:
- Activate conda environment
- Start training with default configuration
- Save checkpoints to `outputs/isaac_sim_experiment/`
- Enable TensorBoard logging

**Custom dataset path:**
```bash
bash run_training.sh data/yolo_format_dataset
```

### Step 5: Monitor Training (Optional)

In a separate terminal:
```bash
conda activate seam_dino
tensorboard --logdir outputs/isaac_sim_experiment
```

Then open http://localhost:6006 in your browser.

---

## Manual Commands (Alternative to Shell Scripts)

If you prefer to run commands manually:

### Setup
```bash
conda env create -f environment.yml
conda activate seam_dino
pip install -r requirements.txt
python verify_setup.py
```

### Convert Dataset
```bash
conda activate seam_dino
python convert_color_masks_to_yolo.py \
  --data_root /home/saketh/10xSim/isaac_sim/data_collection/data_train \
  --rgb_dir rgb \
  --mask_dir segmentation \
  --output_dir data/yolo_format_dataset \
  --train_split 0.8 \
  --min_area 100
```

### Train Model
```bash
conda activate seam_dino
python train_isaac.py \
  --data_path data/yolo_format_dataset \
  --output_dir outputs/isaac_sim_experiment \
  --model dinov3/vitb16-eomt-inst-coco \
  --epochs 100 \
  --batch_size 8 \
  --lr 2e-4 \
  --image_size 640 640 \
  --num_workers 4 \
  --tensorboard
```

---

## Dataset Format

### Color Mappings

The converter recognizes these RGB colors (BGR in code):
- **Background (0)**: Black [0, 0, 0]
- **Wall Base (1)**: Gray [128, 128, 128]
- **Horizontal Seam (2)**: Yellow [255, 255, 0]
- **Vertical Seam (3)**: Cyan [0, 255, 255]
- **Sprayed Area (4)**: Green [0, 255, 0]
- **Electrical Outlet (5)**: Red [255, 0, 0]

### Output Structure

After conversion, the dataset will be organized as:
```
data/yolo_format_dataset/
├── images/
│   ├── train/
│   │   ├── rgb_000001.jpg
│   │   └── ...
│   └── val/
│       ├── rgb_000100.jpg
│       └── ...
└── labels/
    ├── train/
    │   ├── rgb_000001.txt
    │   └── ...
    └── val/
        ├── rgb_000100.txt
        └── ...
```

---

## Training Configuration

### Default Settings

- **Model**: `dinov3/vitb16-eomt-inst-coco` (pre-trained on COCO)
- **Epochs**: 100
- **Batch size**: 8
- **Learning rate**: 2e-4
- **Image size**: 640x640
- **Classes**: 6 (background, wall_base, horizontal_seam, vertical_seam, sprayed_area, electrical_outlet)

### Model Options

- `dinov3/vits16-eomt-inst-coco` - Small (21.6M params, faster, less memory)
- `dinov3/vitb16-eomt-inst-coco` - Base (85.7M params, recommended)
- `dinov3/vitl16-eomt-inst-coco` - Large (303.2M params, better accuracy, more memory)

### Custom Training Parameters

Edit `run_training.sh` or run directly:
```bash
conda activate seam_dino
python train_isaac.py \
  --data_path data/yolo_format_dataset \
  --output_dir outputs/my_experiment \
  --model dinov3/vits16-eomt-inst-coco \
  --epochs 50 \
  --batch_size 16 \
  --lr 1e-4 \
  --image_size 512 512
```

---

## Output Files

After training, you'll find:
- `outputs/isaac_sim_experiment/exported_models/exported_best.pt` - Best model (highest validation mAP)
- `outputs/isaac_sim_experiment/exported_models/exported_last.pt` - Last checkpoint
- `outputs/isaac_sim_experiment/` - TensorBoard logs

---

## Inference

### Single Image
```bash
conda activate seam_dino
python inference.py \
  --checkpoint outputs/isaac_sim_experiment/exported_models/exported_best.pt \
  --image path/to/image.jpg \
  --save_visualizations
```

### Batch Processing
```bash
conda activate seam_dino
python inference.py \
  --checkpoint outputs/isaac_sim_experiment/exported_models/exported_best.pt \
  --image_dir path/to/images/ \
  --output_dir outputs/inference_results/ \
  --save_visualizations
```

---

## Troubleshooting

### Out of Memory (OOM)
- Reduce batch size: Edit `run_training.sh` and change `--batch_size 8` to `--batch_size 4`
- Reduce image size: Change `--image_size 640 640` to `--image_size 512 512`
- Use smaller model: Change `--model dinov3/vitb16-eomt-inst-coco` to `--model dinov3/vits16-eomt-inst-coco`

### Missing Dependencies
```bash
conda activate seam_dino
pip install -r requirements.txt
python verify_setup.py
```

### Conda Environment Issues
```bash
# Recreate environment
conda deactivate
conda env remove -n seam_dino
bash setup_and_verify.sh
```

### Resume Training
```bash
# Resume from best checkpoint
conda activate seam_dino
python train_isaac.py \
  --resume outputs/isaac_sim_experiment/exported_models/exported_best.pt \
  --data_path data/yolo_format_dataset \
  --output_dir outputs/isaac_sim_experiment_continued \
  --epochs 100 \
  --batch_size 8 \
  --lr 2e-4 \
  --image_size 640 640

# Resume interrupted training
python train_isaac.py \
  --resume_interrupted \
  --data_path data/yolo_format_dataset \
  --output_dir outputs/isaac_sim_experiment \
  --epochs 100 \
  --batch_size 8 \
  --lr 2e-4 \
  --image_size 640 640
```

---

## Project Structure

```
seam_dino/
├── train_isaac.py              # Training script for Isaac Sim dataset
├── inference.py                # Inference script
├── convert_color_masks_to_yolo.py  # Converter for color-coded masks
├── verify_setup.py             # Setup verification script
├── setup_and_verify.sh         # Automated setup (creates conda env + installs deps)
├── convert_dataset.sh          # Dataset conversion script
├── run_training.sh             # Training script
├── setup_conda.sh              # Conda environment setup only
├── environment.yml             # Conda environment file
├── requirements.txt            # Python dependencies
├── README.md                   # This file
└── src/                        # Utility modules
    ├── dataset.py
    ├── model.py
    └── utils.py
```

---

## Shell Scripts Reference

### `setup_and_verify.sh`
Complete setup script that:
- Creates conda environment
- Installs dependencies
- Verifies installation
- Checks script syntax

**Usage:** `bash setup_and_verify.sh`

### `convert_dataset.sh`
Converts color-coded RGB masks to YOLO format.

**Usage:** 
```bash
bash convert_dataset.sh
# Or with custom paths:
bash convert_dataset.sh /path/to/data_root /path/to/output_dir
```

### `run_training.sh`
Runs training with default configuration.

**Usage:**
```bash
bash run_training.sh
# Or with custom dataset path:
bash run_training.sh data/yolo_format_dataset
```

### `setup_conda.sh`
Creates conda environment only (without verification).

**Usage:** `bash setup_conda.sh`

---

## References

- [LightlyTrain Documentation](https://docs.lightly.ai/train/stable/instance_segmentation.html)
- [DINOv3 Repository](https://github.com/facebookresearch/dinov3)
- [EoMT Paper](https://arxiv.org/abs/2406.16913)

## License

This project follows the DINOv3 License. See the DINOv3 repository for details.
