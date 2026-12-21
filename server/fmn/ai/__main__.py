"""Запуск: python -m fmn.ai (контейнер ai в docker-compose.yml)."""

import logging

from .service import run

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")

run()
