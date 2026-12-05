/**
 * URL validation, alias rules, rate limiting, delete-token hashing.
 * SSRF rule: we never open a socket to a user-supplied URL.
 */
package com.urlshortener.security;
