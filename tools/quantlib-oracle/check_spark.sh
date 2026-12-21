#!/usr/bin/env bash
# The Spark lane (manual: it needs Docker and pulls apache/spark): the fitter's statement, run on open-source Spark,
# judged against answers.jsonl.gz. Usage: tools/quantlib-oracle/check_spark.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
docker run --rm -v "$here":/oracle:ro "${SPARK_IMAGE:-apache/spark:latest}" /opt/spark/bin/spark-submit /oracle/check_spark.py 2>&1 | grep -E '^JUDGE'
