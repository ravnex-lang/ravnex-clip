FROM python:3.11-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 WHISPER_DEVICE=cpu WHISPER_COMPUTE=int8
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg fonts-dejavu-core ca-certificates && rm -rf /var/lib/apt/lists/*
WORKDIR /srv
COPY ravnex_local/requirements.txt /srv/requirements.txt
RUN pip install --no-cache-dir -r /srv/requirements.txt
COPY ravnex_local /srv/ravnex_local
RUN mkdir -p /data
EXPOSE 8765
CMD ["uvicorn", "ravnex_local.app:app", "--host", "0.0.0.0", "--port", "8765"]
