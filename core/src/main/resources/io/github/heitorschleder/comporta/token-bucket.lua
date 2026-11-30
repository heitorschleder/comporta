-- Token bucket as GCRA (generic cell rate algorithm): one value per client, the "theoretical arrival time" (TAT),
-- the moment the bucket would be full again. All times are integer microseconds of Redis server time.
-- KEYS[1]  the client's bucket
-- ARGV[1]  emission interval T: microseconds per refilled token
-- ARGV[2]  capacity C: bucket size
-- ARGV[3]  permits n requested now
-- Returns {allowed (0|1), remaining, retry_after_us, reset_after_us}.
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000000 + tonumber(time[2])
local interval = tonumber(ARGV[1])
local capacity = tonumber(ARGV[2])
local permits = tonumber(ARGV[3])

local tat = tonumber(redis.call('GET', KEYS[1]) or now)
if tat < now then
    tat = now
end
-- After the limit was changed to a smaller bucket or a faster refill, an old TAT can lie further ahead than the
-- new settings allow; treat it as an empty bucket under the new settings.
-- The clamped value is stored at once, since a denied call below writes nothing.
if tat > now + capacity * interval then
    tat = now + capacity * interval
    redis.call('SET', KEYS[1], string.format('%d', tat), 'PX', math.ceil((tat - now) / 1000))
end

local new_tat = tat + permits * interval
local allow_at = new_tat - capacity * interval
if now < allow_at then
    return {0, math.max(0, math.floor((now + capacity * interval - tat) / interval)), allow_at - now, tat - now}
end

-- The key expires exactly when the bucket is full again, which is the same as having no key at all.
redis.call('SET', KEYS[1], string.format('%d', new_tat), 'PX', math.ceil((new_tat - now) / 1000))
return {1, math.floor((now + capacity * interval - new_tat) / interval), 0, new_tat - now}
