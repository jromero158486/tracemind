# syntax=docker/dockerfile:1
# eventpipe ingest server (jromero158486/eventpipe, private). The source comes from a local checkout passed as the
# build context "eventpipe-src" (docker-compose.eventpipe.yml); nothing of it is copied into this repository.
FROM python:3.12-slim
RUN --mount=type=bind,from=eventpipe-src,target=/src,rw \
    pip install --no-cache-dir --root-user-action=ignore "/src[server]"
RUN useradd --system --uid 10001 app && mkdir /data && chown app /data
USER app
EXPOSE 8000
CMD ["python", "-m", "eventpipe_server", "--host", "0.0.0.0", "--port", "8000"]
