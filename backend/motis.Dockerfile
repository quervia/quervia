# MOTIS 2.11.4 (MIT) plans transit in all of Germany (#37). The release is one statically linked binary and its web UI,
# which the gateway never forwards; Python only unpacks the .tar.bz2. The tile profiles stay out, tiles come from our own service.
FROM python:3.13.9-slim-bookworm@sha256:b685a4fa58bb19d1814d78a1ec0f0208f351452724f78b20212c984d6e124a34 AS unpack
ADD --checksum=sha256:b521bb29c961a3b994ff4dac663778ba64fee7b4cfaf3f2b20ff1d5e1d15e0dc \
    https://github.com/motis-project/motis/releases/download/v2.11.4/motis-linux-amd64.tar.bz2 /tmp/motis.tar.bz2
RUN python -c "import tarfile; archive = tarfile.open('/tmp/motis.tar.bz2', 'r:bz2'); \
archive.extractall('/opt/motis', [m for m in archive if m.name.removeprefix('./').split('/')[0] in ('motis', 'ui')], filter='data')" \
    && chmod -R a+rX,a-w /opt/motis && chmod 0555 /opt/motis/motis

FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0
COPY --from=unpack /opt/motis /opt/motis
# Mount point of the rental volume (#78): whichever container mounts the fresh volume first hands it this owner, so rental-fetch
# can write there also when the transit service came first.
RUN mkdir /rental && chown 65534:65534 /rental
USER 65534:65534
ENTRYPOINT ["/opt/motis/motis"]
CMD ["server"]
