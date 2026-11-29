/*
 * Copyright 2017-2026 Tim Segall
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.cobber.fta;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Used to capture the members for a set of items - defined either inline or via a file or resource.
 */
public class Content {
	/** type describes the supplied content and must be one of 'inline', 'file' or 'resource'. */
	public String type;
	/** If type is inline - then this is the set of members allowed. */
	public String[] members;
	/** If type is 'file' or 'resource' then this provides the name of the file/resource. */
	public String reference;

	private static final String INLINE = "inline";

	public Content() {
	}

	public Content(final String type, final String reference) {
		this.type = type;
		this.reference = reference;
	}

	public Content(final String[] members) {
		this.type = INLINE;
		this.members = members;
	}

	@JsonIgnore
	public String getCacheKey() {
		// Key inline content on the full member list (length-prefixed so it is unambiguous) - a hash alone can collide,
		// which would cause two different plugins to share one cached member set.
		if (INLINE.equals(type)) {
			final StringBuilder key = new StringBuilder(type).append("---");
			if (members != null)
				for (final String member : members)
					key.append(member.length()).append(':').append(member);
			return key.toString();
		}

		return type + "---" +  reference;
	}

	@Override
	public String toString() {
		if (INLINE.equals(type))
			return type + "---" + (members == null ? 0 : members.length) + " members";

		return getCacheKey();
	}
}
