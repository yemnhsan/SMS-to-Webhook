# Multi-stage production Dockerfile for Render, Railway, Fly.io, or any Docker host
FROM node:20-alpine AS builder

WORKDIR /app

# 1. Build shared package
COPY shared/package*.json ./shared/
RUN cd shared && npm ci
COPY shared/tsconfig.json ./shared/
COPY shared/src ./shared/src
RUN cd shared && npm run build

# 2. Build server package
COPY server/package*.json ./server/
RUN cd server && npm ci
COPY server/tsconfig.json ./server/
COPY server/src ./server/src
RUN cd server && npm run build

# 3. Slim runtime image
FROM node:20-alpine AS runner

WORKDIR /app/server
ENV NODE_ENV=production
ENV HOST=0.0.0.0
ENV PORT=8787
ENV DATA_DIR=/data

COPY --from=builder /app/shared/package.json /app/shared/package.json
COPY --from=builder /app/shared/dist /app/shared/dist
COPY --from=builder /app/server/package*.json /app/server/
RUN npm ci --omit=dev
COPY --from=builder /app/server/dist /app/server/dist

RUN mkdir -p /data/uploads

EXPOSE 8787

CMD ["node", "dist/index.js"]
