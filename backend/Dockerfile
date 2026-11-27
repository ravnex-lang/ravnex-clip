FROM python:3.11-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 RAVNEX_DATA=/data HF_HOME=/models
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg fonts-noto-core libgomp1 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt
COPY api.py engine.py ./
RUN mkdir /data /models
EXPOSE 8765
CMD ["uvicorn", "api:app", "--host", "0.0.0.0", "--port", "8765", "--workers", "1"]