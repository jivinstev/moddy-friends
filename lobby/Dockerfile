# The friends lobby (docs/LOBBY_PROTOCOL.md): one Python file, standard library only, nothing installed.
# python:3.12-slim, pinned by its digest so a rebuild is the same base. Build from this directory:
#   docker build -t moddy-lobby lobby/
ARG REGISTRY=docker.io
FROM ${REGISTRY}/library/python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016
WORKDIR /app
COPY lobby.py /app/lobby.py
USER 10001:10001
# Unbuffered, so a count reaches the log at once. LOBBY_PROXY_HOPS=1: behind the platform's front end the caller's
# address (used only for the per-address rate limit, never logged) is the last hop of X-Forwarded-For.
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PORT=8080 LOBBY_PROXY_HOPS=1
CMD ["python3", "/app/lobby.py"]
