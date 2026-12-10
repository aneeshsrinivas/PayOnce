-- Run against postgres to initialize the isolated integration-test database
SELECT 'CREATE DATABASE payonce_test'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'payonce_test')\gexec
