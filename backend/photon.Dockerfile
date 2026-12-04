FROM eclipse-temurin:21-jre@sha256:d77e090ae1f6970c047b443c6f0a6c1358b0426d44432bb5a7753408cd43de0d
ADD --checksum=sha256:a89707c0045e4807b2a1180e132e68e108d998709f48b6c94b98a6e281f571a5 \
    https://github.com/komoot/photon/releases/download/1.3.0/photon-1.3.0.jar /opt/photon.jar
# A fresh volume takes over this owner, so the unprivileged importer and server can write the index there.
RUN mkdir /photon && chown 65534:65534 /photon && chmod 0444 /opt/photon.jar
USER 65534:65534
ENTRYPOINT ["java", "-jar", "/opt/photon.jar"]
CMD ["serve", "-listen-ip", "0.0.0.0", "-data-dir", "/photon"]
