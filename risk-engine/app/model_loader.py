"""Trusted repository-controlled model artifact loader with checksum & version verification."""
import hashlib
import json
import os
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, Optional
import joblib
import sklearn

ARTIFACTS_DIR = Path(__file__).resolve().parent.parent / "artifacts"
DEFAULT_MODEL_PATH = ARTIFACTS_DIR / "risk_model.joblib"
DEFAULT_METADATA_PATH = ARTIFACTS_DIR / "model_metadata.json"


@dataclass
class LoadedModel:
    pipeline: Any
    metadata: Dict[str, Any]


def load_trusted_artifact(
    model_path: Optional[Path] = None,
    metadata_path: Optional[Path] = None,
) -> LoadedModel:
    m_path = model_path or Path(os.environ.get("RISK_MODEL_PATH", str(DEFAULT_MODEL_PATH)))
    meta_path = metadata_path or Path(os.environ.get("RISK_METADATA_PATH", str(DEFAULT_METADATA_PATH)))

    if not m_path.exists():
        raise FileNotFoundError(f"Model artifact not found: {m_path.name}")
    if not meta_path.exists():
        raise FileNotFoundError(f"Model metadata not found: {meta_path.name}")

    with open(meta_path, "r", encoding="utf-8") as f:
        metadata = json.load(f)

    expected_sha = metadata.get("artifactSha256")
    if expected_sha:
        actual_sha = hashlib.sha256(m_path.read_bytes()).hexdigest()
        if actual_sha != expected_sha:
            raise ValueError(f"Artifact checksum mismatch: expected {expected_sha[:12]}, got {actual_sha[:12]}")

    trained_sklearn = metadata.get("sklearnVersion")
    if trained_sklearn and trained_sklearn != sklearn.__version__:
        raise RuntimeError(
            f"scikit-learn version mismatch: artifact={trained_sklearn}, runtime={sklearn.__version__}"
        )

    pipeline = joblib.load(m_path)
    return LoadedModel(pipeline=pipeline, metadata=metadata)
