-- Sliding window log: a sorted set per client with one member per granted permit, scored by the time it was
-- granted. Exact (no boundary bursts as with fixed windows), at the cost of `limit` entries per client.
-- All times are integer microseconds of Redis server time.
-- KEYS[1]  the client's log
-- ARGV[1]  window W in microseconds
-- ARGV[2]  limit L: permits allowed in any window
-- ARGV[3]  permits n requested now
-- ARGV[4]  a unique id for this call (two calls in the same microsecond must not overwrite each other's members)
-- Returns {allowed (0|1), remaining, retry_after_us, reset_after_us}.
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000000 + tonumber(time[2])
local window = tonumber(ARGV[1])
local limit = tonumber(ARGV[2])
local permits = tonumber(ARGV[3])

-- Timestamps are passed as integer strings, so no float formatting is involved.
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', string.format('%d', now - window))
local count = redis.call('ZCARD', KEYS[1])

if count + permits > limit then
    -- The request fits once the (count + n - L) oldest permits have left the window.
    local index = count + permits - limit - 1
    local needed = redis.call('ZRANGE', KEYS[1], index, index, 'WITHSCORES')
    local newest = redis.call('ZRANGE', KEYS[1], -1, -1, 'WITHSCORES')
    -- max(0, …): after the limit was lowered, the log can hold more entries than the new limit.
    return {0, math.max(0, limit - count), tonumber(needed[2]) + window - now, tonumber(newest[2]) + window - now}
end

for i = 1, permits do
    redis.call('ZADD', KEYS[1], string.format('%d', now), ARGV[4] .. ':' .. i)
end
redis.call('PEXPIRE', KEYS[1], math.ceil(window / 1000))
return {1, limit - count - permits, 0, window}
