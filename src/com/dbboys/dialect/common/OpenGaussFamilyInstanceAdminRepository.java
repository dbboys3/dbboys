package com.dbboys.dialect.common;

/**
 * Shared instance-admin implementation for the openGauss family (openGauss, GBase 8c).
 * {@code systemOwnerName()} stays dialect-specific: it is the OS user that ran
 * the installer ({@code omm} for openGauss, {@code gbase} for GBase 8c).
 */
public abstract class OpenGaussFamilyInstanceAdminRepository extends PostgreSqlFamilyInstanceAdminRepository {
}
