# Admin console, packaged from a Next.js standalone build made on the host (see README.md).
# openbank-admin-ui/Dockerfile also bakes CI evidence that only exists in the platform's pipeline;
# pages that show it say it is unavailable here.
# The build context is openbank-admin-ui.
FROM node:26-alpine
WORKDIR /app
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
COPY --chown=node:node .next/standalone ./
COPY --chown=node:node .next/static ./.next/static
COPY public ./public
COPY *.json ./
USER node
EXPOSE 3000
CMD ["node", "server.js"]
