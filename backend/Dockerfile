FROM python:3.13.9-slim-bookworm@sha256:b685a4fa58bb19d1814d78a1ec0f0208f351452724f78b20212c984d6e124a34
WORKDIR /app
COPY server.py release.py transit.py motis.py services.py geoip.py realtime.py siri.py rental.py traffic.py nrw_works.py bavaria_works.py saxony_works.py mecklenburg_works.py partial_closures.py protobuf.py search_terms.json ./
COPY certificates ./certificates
# A fresh volume takes over this owner, so the unprivileged fetchers can write their snapshot, rental and traffic files there.
RUN mkdir /snapshot /rental /traffic && chown 65534:65534 /snapshot /rental /traffic
USER 65534:65534
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
CMD ["python", "server.py"]
