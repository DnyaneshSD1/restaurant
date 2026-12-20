FROM node:22-alpine AS build
WORKDIR /repo/web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY api /repo/api
COPY tokens /repo/tokens
COPY web .
RUN npm run build && npm prune --omit=dev
FROM node:22-alpine
WORKDIR /app
ENV NODE_ENV=production
COPY --from=build /repo/web/node_modules node_modules
COPY --from=build /repo/web/build build
COPY --from=build /repo/web/package.json .
USER node
EXPOSE 3000
CMD ["npm","start"]
