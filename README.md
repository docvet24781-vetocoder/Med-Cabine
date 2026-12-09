# Med-Cabine

Excel workbook project for tracking purchases and daily operations.

## Contents
- `build_workbook.py`: workbook generation logic.
- `test_build_workbook.py`: automated regression tests.
- `requirements.txt`: Python dependencies.
- `.github/workflows/quality.yml`: GitHub Actions quality workflow.

## Build

```bash
python -m pip install -r requirements.txt
python build_workbook.py
```

See the source and tests for implementation details. The private workbook containing purchase data is intentionally not stored in this public repository.
