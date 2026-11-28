FROM ghcr.io/cirruslabs/android-sdk:35

ENV DEBIAN_FRONTEND=noninteractive
ENV ANDROID_HOME=/opt/android-sdk
ENV ANDROID_SDK_ROOT=/opt/android-sdk
ENV DATA_DIR=/var/data
WORKDIR /opt/brawl-engine

RUN apt-get update && apt-get install -y --no-install-recommends nodejs npm unzip zip git ca-certificates && rm -rf /var/lib/apt/lists/*
COPY package.json ./
RUN npm install --omit=dev
COPY server.js ./
RUN mkdir -p /var/data/uploads /var/data/outputs /var/data/logs
EXPOSE 10000
CMD ["npm", "start"]
