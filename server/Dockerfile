FROM python:3.13-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PIP_NO_CACHE_DIR=1

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY fmn ./fmn

# Приложение работает не от root: если его когда-нибудь пробьют, внутри
# окажется пользователь без прав. Номер зафиксирован — именно ему на хосте
# отдаётся файл мастер-ключа (docs/deploy.md, шаг 7).
RUN groupadd --system --gid 10001 fmn \
 && useradd --system --uid 10001 --gid fmn --no-create-home --shell /usr/sbin/nologin fmn \
 && mkdir -p /data/attachments /data/releases \
 && chown -R fmn:fmn /data
USER 10001:10001

EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=4).status==200 else 1)"

# Каким прокси верить в заголовке X-Forwarded-For, uvicorn берёт из переменной
# FORWARDED_ALLOW_IPS — в docker-compose.yml это фиксированный адрес Caddy.
# Без неё uvicorn верит только 127.0.0.1, то есть никому снаружи контейнера.
CMD ["uvicorn", "fmn.main:app", "--host", "0.0.0.0", "--port", "8000", "--proxy-headers"]
