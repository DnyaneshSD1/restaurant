# First-time database setup on AWS: creates the roles and the database as RDS's master user, then exits.
# Build from the repository root: docker build -f infra/db-setup/Dockerfile .
FROM postgres:16-alpine
COPY infra/postgres/init-roles.sh /init-roles.sh
USER postgres
ENTRYPOINT ["sh", "/init-roles.sh"]
