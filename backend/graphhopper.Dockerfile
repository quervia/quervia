FROM eclipse-temurin:21-jre@sha256:d77e090ae1f6970c047b443c6f0a6c1358b0426d44432bb5a7753408cd43de0d
ADD --checksum=sha256:8462f758d9ea49edaded557cec5c687a0a24f004ec371cd4daaeb0534824ea33 \
    https://repo1.maven.org/maven2/com/graphhopper/graphhopper-web/11.1/graphhopper-web-11.1.jar /opt/graphhopper.jar
COPY graphhopper.yml /opt/bicycle-elevation.yml
COPY bike_climb.json /opt/custom_models/bike_climb.json
COPY car.yml /opt/car.yml
# Bicycle graphs built before heights need the config without them: GraphHopper refuses a graph whose dimension differs.
RUN sed -e '/^  graph\.elevation\./d' -e 's/, average_slope, max_slope$//' -e 's/\[bike\.json, bike_climb\.json\]/[bike.json]/' \
        /opt/bicycle-elevation.yml > /opt/bicycle.yml \
    && ! grep -v '^ *#' /opt/bicycle.yml | grep -qE 'elevation\.|slope|bike_climb' \
    && grep -q 'custom_model_files: \[bike.json\]$' /opt/bicycle.yml
# The same with landmarks, for car graphs built with them: a request may then block roads (closures) at the cost of speed.
RUN sed 's/^  profiles_lm: \[\]$/  profiles_lm: [{profile: car}]/' /opt/car.yml > /opt/car-landmarks.yml \
    && grep -q 'profiles_lm: \[{profile: car}\]' /opt/car-landmarks.yml \
    && chmod 0444 /opt/graphhopper.jar /opt/bicycle.yml /opt/bicycle-elevation.yml /opt/custom_models/bike_climb.json /opt/car.yml /opt/car-landmarks.yml
USER 65534:65534
ENTRYPOINT ["java", "-jar", "/opt/graphhopper.jar"]
CMD ["server", "/opt/bicycle.yml"]
