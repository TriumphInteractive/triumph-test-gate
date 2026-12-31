<html>
<head>
    <title>Reviews of ${product}</title>
</head>
<body>
<p class="note">${note}</p>
<ul>
    <g:each in="${reviews}" var="review">
        <g:render template="/review/line" plugin="reviews" model="[review: review]"/>
    </g:each>
</ul>
</body>
</html>
